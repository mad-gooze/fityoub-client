import Foundation
import HealthKit

struct HealthAccount {
  var age: Int?
  var heightCm: Int?
  var male: Bool?
  var lastWeightKg: Double?
}

final class HealthStore {
  private let store = HKHealthStore()
  private let bodyMass = HKQuantityType.quantityType(forIdentifier: .bodyMass)!
  private let height = HKQuantityType.quantityType(forIdentifier: .height)!
  private let heartRate = HKQuantityType.quantityType(forIdentifier: .heartRate)!
  private let bodyFat = HKQuantityType.quantityType(forIdentifier: .bodyFatPercentage)!
  private let leanMass = HKQuantityType.quantityType(forIdentifier: .leanBodyMass)!
  private let bodyMassIndex = HKQuantityType.quantityType(forIdentifier: .bodyMassIndex)!

  func open(completion: @escaping (Result<HealthAccount, Error>) -> Void) {
    guard HKHealthStore.isHealthDataAvailable() else {
      completion(.failure(HealthError("Apple Health is not available on this iPhone.")))
      return
    }
    let share: Set<HKSampleType> = [bodyMass, heartRate, bodyFat, leanMass, bodyMassIndex]
    let read: Set<HKObjectType> = [bodyMass, height, heartRate, HKCharacteristicType.characteristicType(forIdentifier: .dateOfBirth)!, HKCharacteristicType.characteristicType(forIdentifier: .biologicalSex)!]
    store.requestAuthorization(toShare: share, read: read) { [weak self] _, error in
      if let error {
        completion(.failure(error))
        return
      }
      self?.load(completion: completion)
    }
  }

  func save(kg: Double, heart: Int?, fatPercent: Double?, heightCm: Int?, at: Date, completion: @escaping (Error?) -> Void) {
    var samples: [HKQuantitySample] = []
    let mass = HKQuantity(unit: .gramUnit(with: .kilo), doubleValue: kg)
    samples.append(HKQuantitySample(type: bodyMass, quantity: mass, start: at, end: at))
    if let heart {
      let unit = HKUnit.count().unitDivided(by: .minute())
      samples.append(HKQuantitySample(type: heartRate, quantity: HKQuantity(unit: unit, doubleValue: Double(heart)), start: at, end: at))
    }
    if let fatPercent, (1.0...75.0).contains(fatPercent) {
      let unit = HKUnit.percent()
      samples.append(HKQuantitySample(type: bodyFat, quantity: HKQuantity(unit: unit, doubleValue: fatPercent / 100.0), start: at, end: at))
      let leanKg = kg * (1 - fatPercent / 100)
      if leanKg > 0 && leanKg < kg {
        samples.append(HKQuantitySample(type: leanMass, quantity: HKQuantity(unit: .gramUnit(with: .kilo), doubleValue: leanKg), start: at, end: at))
      }
    }
    if let heightCm, heightCm > 0 {
      let meters = Double(heightCm) / 100
      let bmi = kg / (meters * meters)
      if (10.0...80.0).contains(bmi) {
        samples.append(HKQuantitySample(type: bodyMassIndex, quantity: HKQuantity(unit: .count(), doubleValue: bmi), start: at, end: at))
      }
    }
    store.save(samples) { _, error in
      completion(error)
    }
  }

  private func load(completion: @escaping (Result<HealthAccount, Error>) -> Void) {
    let group = DispatchGroup()
    var age: Int?
    var male: Bool?
    var heightCm: Int?
    var lastWeight: Double?
    var failure: Error?

    if let born = try? store.dateOfBirthComponents().date {
      age = Calendar.current.dateComponents([.year], from: born, to: Date()).year
    }
    if let sex = try? store.biologicalSex().biologicalSex {
      if sex == .male { male = true }
      if sex == .female { male = false }
    }

    group.enter()
    latest(bodyMass, unit: .gramUnit(with: .kilo)) { value, error in
      lastWeight = value
      if failure == nil { failure = error }
      group.leave()
    }
    group.enter()
    latest(height, unit: .meterUnit(with: .centi)) { value, error in
      if let value { heightCm = Int(value.rounded()) }
      if failure == nil { failure = error }
      group.leave()
    }
    group.notify(queue: .main) {
      if let failure {
        completion(.failure(failure))
        return
      }
      completion(.success(HealthAccount(age: age, heightCm: heightCm, male: male, lastWeightKg: lastWeight)))
    }
  }

  private func latest(_ type: HKQuantityType, unit: HKUnit, completion: @escaping (Double?, Error?) -> Void) {
    let sort = NSSortDescriptor(key: HKSampleSortIdentifierEndDate, ascending: false)
    let query = HKSampleQuery(sampleType: type, predicate: nil, limit: 1, sortDescriptors: [sort]) { _, samples, error in
      let sample = samples?.first as? HKQuantitySample
      completion(sample?.quantity.doubleValue(for: unit), error)
    }
    store.execute(query)
  }
}

struct HealthError: LocalizedError {
  let message: String
  init(_ message: String) { self.message = message }
  var errorDescription: String? { message }
}
