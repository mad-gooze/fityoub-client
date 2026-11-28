import Foundation

final class ScaleSession {
  var liveKg: Double?
  var lockedKg: Double?
  var stable = false
  var heart: Int?
  var done = false
  var fatRequested = false
  var fatAcked = false
  let impedance = Impedance()

  private let userFrame: [UInt8]
  private var userInfoStarted = false
  private var userInfoStopped = false
  private var userInfoNext: TimeInterval = 0
  private var outbox: [[UInt8]] = []
  private var heartRequested = false
  private var heartAcked = false
  private var settled = false

  init(sexMale: Bool, heightCm: Int, age: Int) {
    userFrame = ScaleSession.userInfoFrame(sexMale: sexMale, heightCm: heightCm, age: age)
  }

  func ingest(_ bytes: [UInt8], now: TimeInterval = Date().timeIntervalSince1970) -> [[UInt8]] {
    if bytes.count >= 3 && bytes[0] == 0xfa { handle(bytes) }
    return pollWrites(now)
  }

  func pollWrites(_ now: TimeInterval = Date().timeIntervalSince1970) -> [[UInt8]] {
    var out: [[UInt8]] = []
    if userInfoStarted && !userInfoStopped && now >= userInfoNext {
      out.append(userFrame)
      userInfoNext = now + 0.2
    }
    if !outbox.isEmpty {
      out.append(contentsOf: outbox)
      outbox.removeAll()
    }
    return out
  }

  private func handle(_ bytes: [UInt8]) {
    if !userInfoStarted {
      userInfoStarted = true
      userInfoNext = 0
    }
    if bytes[1] == 0x09 { userInfoStopped = true }
    let cmd = bytes[2]
    let flags = bytes.count > 3 ? bytes[3] : 0
    let bit0 = flags & 0x01 != 0
    let bit1 = flags & 0x02 != 0
    let bit7 = flags & 0x80 != 0

    if cmd == 0xd0 && bytes.count >= 8 {
      let raw = (Int(bytes[6]) << 8) | Int(bytes[7])
      let divisorCode = Int(bytes[5] >> 4) & 0xf
      let kg = ScaleSession.decodeWeight(raw, divisorCode)
      if settled && (kg == nil || (kg ?? 0) < 1) {
        clearReading()
      } else if let kg, kg > 0 {
        liveKg = kg
        if bit0 && kg >= 1 && kg != lockedKg {
          lockedKg = kg
          stable = true
          queue([0xfd, 0x07, 0xd0, 0x01, 0x00, 0x00])
        }
        if !bit0 { stable = false }
        if !bit1 && bit7, let held = lockedKg, held >= 1, !done {
          done = true
          settled = true
        }
      }
    }

    if cmd == 0xd1 && bit0 && !fatRequested {
      fatRequested = true
      queue([0xfd, 0x08, 0xd1, 0x00, 0x11, 0x00, 0x00])
    }
    if cmd == 0xd1 && bit0 && fatRequested && bytes.count >= 16 && bytes[5] != 0 {
      readImpedance(bytes, 6)
      readImpedance(bytes, 11)
      if !impedance.complete {
        queue([0xfd, 0x08, 0xd1, 0x00, bytes[4], 0x00, 0x00])
      } else if bit1 && !fatAcked {
        fatAcked = true
        queue([0xfd, 0x08, 0xd1, 0x01, bytes[4], 0x00, 0x00])
      }
    }

    if cmd == 0xd2 && bit1 && !heartRequested {
      heartRequested = true
      queue([0xfd, 0x07, 0xd2, 0x00, 0x00, 0x00])
    }
    if cmd == 0xd2 && bit1 && bit7 && heartRequested && bytes.count > 5 {
      let bpm = Int(bytes[5])
      if (1...300).contains(bpm) { heart = bpm }
      if !heartAcked {
        heartAcked = true
        queue([0xfd, 0x07, 0xd2, 0x01, 0x00, 0x00])
        if let held = lockedKg, held >= 1 {
          done = true
          settled = true
        }
      }
    }
  }

  private func readImpedance(_ bytes: [UInt8], _ offset: Int) {
    let meta = bytes[offset]
    guard let freq = ScaleSession.freqs[Int(meta >> 4) & 0xf],
          let part = ScaleSession.parts[Int(meta) & 0xf] else { return }
    let value = (UInt32(bytes[offset + 1]) << 24) |
      (UInt32(bytes[offset + 2]) << 16) |
      (UInt32(bytes[offset + 3]) << 8) |
      UInt32(bytes[offset + 4])
    if freq == "z20" { impedance.z20[part] = value } else { impedance.z100[part] = value }
  }

  private func clearReading() {
    liveKg = nil
    lockedKg = nil
    stable = false
    heart = nil
    done = false
    fatRequested = false
    fatAcked = false
    heartRequested = false
    heartAcked = false
    impedance.z20.removeAll()
    impedance.z100.removeAll()
    settled = false
  }

  private func queue(_ bytes: [UInt8]) {
    outbox.append(ScaleSession.withChecksum(bytes))
  }

  final class Impedance {
    var z20: [String: UInt32] = [:]
    var z100: [String: UInt32] = [:]
    var complete: Bool {
      ScaleSession.parts.values.allSatisfy { z20[$0] != nil && z100[$0] != nil }
    }
  }

  static func decodeWeight(_ raw: Int, _ divisorCode: Int) -> Double? {
    guard let divisor = divisors[divisorCode] else { return nil }
    if raw < 1000 { return Double(raw) / Double(divisor) }
    let tenths = (raw + 5) / 10
    let den = divisor / 10
    if den == 0 { return Double(raw) / Double(divisor) }
    return Double(tenths) / Double(den)
  }

  private static func userInfoFrame(sexMale: Bool, heightCm: Int, age: Int) -> [UInt8] {
    withChecksum([
      0xfd, 0x12, 0xc1, 0x00, 0x01, 0x00,
      sexMale ? 1 : 0, UInt8(heightCm & 0xff), UInt8(age & 0xff), 0x00, 0x20,
      0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
    ])
  }

  private static func withChecksum(_ bytes: [UInt8]) -> [UInt8] {
    var x: UInt8 = 0
    for byte in bytes { x ^= byte }
    return bytes + [x]
  }

  private static let divisors = [0: 1, 1: 10, 2: 100, 3: 1000, 4: 20, 5: 200]
  private static let parts = [2: "leftArm", 3: "rightArm", 4: "leftLeg", 5: "rightLeg", 10: "trunk"]
  private static let freqs = [2: "z20", 5: "z100"]
}
