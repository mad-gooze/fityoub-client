import Foundation
import HealthKit

struct HealthWrite: Codable {
  var id: String
  var kg: Double?
  var heart: Int?
  var at: String
}

struct HealthResult: Codable {
  var id: String
  var ok: Bool
  var weightId: String?
  var heartId: String?
  var error: String?
}

final class HealthStore {
  private let store = HKHealthStore()
  private let bodyMass = HKQuantityType.quantityType(forIdentifier: .bodyMass)!
  private let heartRate = HKQuantityType.quantityType(forIdentifier: .heartRate)!

  func save(_ write: HealthWrite, completion: @escaping (HealthResult) -> Void) {
    guard HKHealthStore.isHealthDataAvailable() else {
      completion(HealthResult(id: write.id, ok: false, error: "Apple Health is not available on this iPhone."))
      return
    }
    var share = Set<HKSampleType>()
    if write.kg != nil { share.insert(bodyMass) }
    if write.heart != nil { share.insert(heartRate) }
    guard !share.isEmpty else {
      completion(HealthResult(id: write.id, ok: true))
      return
    }
    store.requestAuthorization(toShare: share, read: []) { [weak self] _, error in
      guard let self else { return }
      if let error {
        completion(HealthResult(id: write.id, ok: false, error: error.localizedDescription))
        return
      }
      let date = Self.date(write.at)
      var samples: [(HKQuantitySample, String)] = []
      if let kg = write.kg {
        if self.store.authorizationStatus(for: self.bodyMass) == .sharingDenied {
          completion(HealthResult(id: write.id, ok: false, error: "Allow Still to write Weight in the Health app."))
          return
        }
        let quantity = HKQuantity(unit: .gramUnit(with: .kilo), doubleValue: kg)
        samples.append((HKQuantitySample(type: self.bodyMass, quantity: quantity, start: date, end: date), "weight"))
      }
      if let heart = write.heart {
        if self.store.authorizationStatus(for: self.heartRate) == .sharingDenied {
          if samples.isEmpty {
            completion(HealthResult(id: write.id, ok: false, error: "Allow Still to write Heart Rate in the Health app."))
            return
          }
        } else {
          let unit = HKUnit.count().unitDivided(by: .minute())
          let quantity = HKQuantity(unit: unit, doubleValue: Double(heart))
          samples.append((HKQuantitySample(type: self.heartRate, quantity: quantity, start: date, end: date), "heart"))
        }
      }
      self.store.save(samples.map(\.0)) { success, error in
        if let error {
          completion(HealthResult(id: write.id, ok: false, error: error.localizedDescription))
          return
        }
        var result = HealthResult(id: write.id, ok: success)
        for (sample, kind) in samples {
          if kind == "weight" { result.weightId = sample.uuid.uuidString }
          if kind == "heart" { result.heartId = sample.uuid.uuidString }
        }
        completion(result)
      }
    }
  }

  private static func date(_ iso: String) -> Date {
    let formatter = ISO8601DateFormatter()
    formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
    return formatter.date(from: iso) ?? ISO8601DateFormatter().date(from: iso) ?? Date()
  }
}
