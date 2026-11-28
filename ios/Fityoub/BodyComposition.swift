import Foundation

enum BodyComposition {
  struct Reading {
    var fatPercent: Double
    var musclePercent: Double
    var waterPercent: Double
  }

  static func read(
    kg: Double,
    age: Int,
    heightCm: Int,
    male: Bool,
    caucasian: Bool,
    impedance: ScaleSession.Impedance
  ) -> Reading? {
    if caucasian {
      guard let resistance = resistance50(impedance) else { return nil }
      return caucasianBody(kg: kg, age: age, heightCm: heightCm, male: male, resistance: resistance)
    }
    return asian(kg: kg, age: age, heightCm: heightCm, impedance: impedance)
  }

  private static func resistance50(_ impedance: ScaleSession.Impedance) -> Double? {
    guard impedance.complete, let z20 = ohms(impedance.z20), let z100 = ohms(impedance.z100) else { return nil }
    let at20 = wholeBody(z20)
    let at100 = wholeBody(z100)
    let fraction = log(50.0 / 20.0) / log(100.0 / 20.0)
    let at50 = at20 + (at100 - at20) * fraction
    guard (200...1500).contains(at50) else { return nil }
    return at50
  }

  private static func ohms(_ encoded: [String: UInt32]) -> [String: Double]? {
    let parts = ["rightArm", "leftArm", "trunk", "rightLeg", "leftLeg"]
    var decoded: [String: Double] = [:]
    for part in parts {
      guard let raw = encoded[part] else { return nil }
      decoded[part] = Double(decode(raw)) / 10.0
    }
    guard segmentOk(decoded["trunk"]!, low: 5, high: 100) else { return nil }
    for part in ["rightArm", "leftArm", "rightLeg", "leftLeg"] {
      guard segmentOk(decoded[part]!, low: 100, high: 700) else { return nil }
    }
    return decoded
  }

  private static func wholeBody(_ ohm: [String: Double]) -> Double {
    let right = ohm["rightArm"]! + ohm["trunk"]! + ohm["rightLeg"]!
    let left = ohm["leftArm"]! + ohm["trunk"]! + ohm["leftLeg"]!
    return (right + left) / 2
  }

  private static func caucasianBody(kg: Double, age: Int, heightCm: Int, male: Bool, resistance: Double) -> Reading? {
    guard (30...200).contains(kg), (12...94).contains(age), (120...220).contains(heightCm) else { return nil }
    let index = Double(heightCm * heightCm) / resistance
    let waterKg = male
      ? 1.203 + 0.449 * index + 0.176 * kg
      : 3.747 + 0.450 * index + 0.113 * kg
    let fatFreeKg = male
      ? -10.68 + 0.65 * index + 0.26 * kg + 0.02 * resistance
      : -9.53 + 0.69 * index + 0.17 * kg + 0.02 * resistance
    guard fatFreeKg > 0, waterKg > 0 else { return nil }
    guard fatFreeKg < kg, waterKg < fatFreeKg else { return nil }
    let fat = (kg - fatFreeKg) / kg * 100
    let muscle = leanPercent(waterTenths: rounding(Float(waterKg * 10)), kg: kg)
    let water = waterKg / kg * 100
    guard (1...75).contains(fat), (1...90).contains(muscle), (1...90).contains(water) else { return nil }
    return Reading(fatPercent: fat, musclePercent: muscle, waterPercent: water)
  }

  private static func asian(kg: Double, age: Int, heightCm: Int, impedance: ScaleSession.Impedance) -> Reading? {
    guard impedance.complete, kg > 0, (0...255).contains(age), (0...255).contains(heightCm) else { return nil }
    let height = UInt32(heightCm)
    if ((height &- 90) & 0xff) > 130 { return nil }
    if age > 99 { return nil }
    let weight = Int(Float(kg) * 10)
    if weight < 100 || weight > 2000 { return nil }
    func encoded(_ freq: [String: UInt32], _ part: String) -> UInt32? {
      freq[part].map(decode)
    }
    guard
      let rightArm20 = encoded(impedance.z20, "rightArm"),
      let leftArm20 = encoded(impedance.z20, "leftArm"),
      let trunk20 = encoded(impedance.z20, "trunk"),
      let rightLeg20 = encoded(impedance.z20, "rightLeg"),
      let leftLeg20 = encoded(impedance.z20, "leftLeg"),
      let rightArm100 = encoded(impedance.z100, "rightArm"),
      let leftArm100 = encoded(impedance.z100, "leftArm"),
      let trunk100 = encoded(impedance.z100, "trunk"),
      let rightLeg100 = encoded(impedance.z100, "rightLeg"),
      let leftLeg100 = encoded(impedance.z100, "leftLeg")
    else { return nil }
    if !inRange(trunk20, low: 50, span: 0x3b6) || !inRange(trunk100, low: 50, span: 0x3b6) { return nil }
    let limbs = [rightArm20, leftArm20, rightLeg20, leftLeg20, rightArm100, leftArm100, rightLeg100, leftLeg100]
    if limbs.contains(where: { !inRange($0, low: 1000, span: 6000) }) { return nil }
    let arms20 = Float(rightArm20 + leftArm20)
    let legs20 = Float(rightLeg20 + leftLeg20)
    let arms100 = Float(rightArm100 + leftArm100)
    let legs100 = Float(rightLeg100 + leftLeg100)
    let trunk20Adjusted = truncating(Float(trunk20) * k04 + k48 + arms20 * k006 + legs20 * k012)
    let trunk100Adjusted = truncating(Float(trunk100) * k04 + k48 + arms100 * k006 + legs100 * k012)
    let heightF = Float(height)
    let heightM2 = heightF * heightF / 10000
    let weightF = Float(weight)
    let bmi = truncating(weightF / heightM2)
    var raw = heightM2 * kHeight2
    raw += heightF * kHeight
    raw += kConstant
    raw += weightF * kWeight
    raw += heightM2 * kTrunk20 / Float(trunk20Adjusted)
    raw += heightM2 * kTrunk100 / Float(trunk100Adjusted)
    raw += heightM2 * kArms20 / arms20
    raw += heightM2 * kLegs20 / legs20
    raw += heightM2 * kArms100 / arms100
    raw += heightM2 * kLegs100 / legs100
    raw += Float(bmi) * kBmi
    var water = raw
    let waterHi = Float(rounding(weightF * kWaterHi))
    let waterLo = Float(rounding(weightF * kWaterLo))
    if water > waterHi { water = waterHi }
    if water < waterLo { water = waterLo }
    let waterTenths = rounding(water)
    var fatFree = rounding(water / kWaterShare)
    let fatFreeCap = rounding(weightF * kFatFreeCap)
    if fatFree > fatFreeCap { fatFree = fatFreeCap }
    let fatTenths = weight - fatFree
    guard weight > 0 else { return nil }
    let fat = Double(fatTenths * 1000 / weight) / 10
    let muscle = leanPercent(waterTenths: waterTenths, kg: kg)
    let waterPercent = Double(waterTenths) / 10 / kg * 100
    guard (1...75).contains(fat), (1...90).contains(muscle), (1...90).contains(waterPercent) else { return nil }
    return Reading(fatPercent: fat, musclePercent: muscle, waterPercent: waterPercent)
  }

  private static func leanPercent(waterTenths: Int, kg: Double) -> Double {
    let protein = truncating(Float(rounding(Float(waterTenths) * kProtein)) + kProteinOffset)
    return Double(protein + waterTenths) / 10 / kg * 100
  }

  private static func inRange(_ value: UInt32, low: UInt32, span: UInt32) -> Bool {
    value &- low <= span
  }

  private static func truncating(_ value: Float) -> Int { Int(value) }
  private static func rounding(_ value: Float) -> Int { Int(value + 0.5) }

  private static let k04 = Float(bitPattern: 0x3ecccccd)
  private static let k006 = Float(bitPattern: 0x3bc49ba6)
  private static let k012 = Float(bitPattern: 0x3c449ba6)
  private static let k48 = Float(bitPattern: 0x42400000)
  private static let kHeight = Float(bitPattern: 0xc0c4dd2f)
  private static let kTrunk20 = Float(bitPattern: 0xc5516000)
  private static let kTrunk100 = Float(bitPattern: 0x4605c000)
  private static let kArms20 = Float(bitPattern: 0xc708e000)
  private static let kLegs20 = Float(bitPattern: 0xc948bc20)
  private static let kArms100 = Float(bitPattern: 0x48821b80)
  private static let kLegs100 = Float(bitPattern: 0x49451520)
  private static let kHeight2 = Float(bitPattern: 0x43493893)
  private static let kWeight = Float(bitPattern: 0x3e7be76d)
  private static let kConstant = Float(bitPattern: 0x4407af1b)
  private static let kBmi = Float(bitPattern: 0xbee3d70a)
  private static let kWaterHi = Float(bitPattern: 0x3f39999a)
  private static let kWaterLo: Float = 0.25
  private static let kWaterShare = Float(bitPattern: 0x3f3ba5e3)
  private static let kFatFreeCap = Float(bitPattern: 0x3f7851ec)
  private static let kProtein = Float(bitPattern: 0x3e8ccccd)
  private static let kProteinOffset = Float(bitPattern: 0xbfae147b)

  private static func decode(_ param: UInt32) -> UInt32 {
    let mixed = (param >> 8) & 0xf0 | (param >> 4) & 0xf
    let packed = (param >> 8) & 0xf00 | param & 0xf | (param >> 12) & 0xf000 | (param >> 4) & 0xf0
    let difference = (packed &- mixed &* ((param >> 20) & 0xf)) & 0xffff
    return difference ^ mixed
  }

  private static func segmentOk(_ ohm: Double, low: Double, high: Double) -> Bool {
    (low...high).contains(ohm)
  }
}
