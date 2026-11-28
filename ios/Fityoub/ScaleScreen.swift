import AudioToolbox
import SwiftUI

@MainActor
final class ScaleModel: ObservableObject {
  @Published var opened = false
  @Published var age = "—"
  @Published var height = "—"
  @Published var lastWeight = "—"
  @Published var sex = "—"
  @Published var people = UserDefaults.standard.string(forKey: "people") ?? ""
  @Published var status = "Opening Apple Health"
  @Published var failed = false
  @Published var weight = "—"
  @Published var fat = "—"
  @Published var muscle = "—"
  @Published var water = "—"
  @Published var heart = "—"
  @Published var canUpload = false
  @Published var uploading = false
  @Published var saved = false
  @Published var needsRetry = false

  private let health = HealthStore()
  private let bluetooth = ScaleBluetooth()
  private var profile: HealthAccount?
  private var session: ScaleSession?
  private var reading: BodyComposition.Reading?
  private var signedIn = false
  private var measuring = false
  private var measuredAt = Date()
  private var timer: Timer?
  private var started = false
  private var armed = true
  private var celebrated = false
  private var reconnecting = false

  func start() {
    if started { return }
    started = true
    needsRetry = false
    failed = false
    opened = false
    measuring = false
    status = "Opening Apple Health"
    health.open { [weak self] result in
      Task { @MainActor in
        guard let self else { return }
        switch result {
        case .failure(let error):
          self.fail(error.localizedDescription)
        case .success(let account):
          self.signedIn(account)
        }
      }
    }
  }

  func retry() {
    started = false
    start()
  }

  func upload() {
    guard let session, let kg = session.lockedKg, canUpload else { return }
    uploading = true
    canUpload = false
    status = "Uploading to Apple Health."
    failed = false
    health.save(kg: kg, heart: session.heart, fatPercent: reading?.fatPercent, heightCm: profile?.heightCm, at: measuredAt) { [weak self] error in
      Task { @MainActor in
        guard let self else { return }
        self.uploading = false
        if let error {
          self.status = error.localizedDescription
          self.failed = true
          self.canUpload = true
        } else {
          self.saved = true
          self.status = "Saved to Apple Health."
          self.failed = false
        }
      }
    }
  }

  private func signedIn(_ account: HealthAccount) {
    profile = account
    signedIn = true
    opened = true
    failed = false
    needsRetry = false
    age = account.age.map(String.init) ?? "—"
    height = account.heightCm.map { "\($0) cm" } ?? "—"
    lastWeight = account.lastWeightKg.map { String(format: "%.1f kg", $0) } ?? "—"
    if account.male == true { sex = "Male" }
    if account.male == false { sex = "Female" }
    guard let male = account.male else {
      fail("Apple Health did not return sex. Set it in the Health app, then try again.")
      return
    }
    if people == "caucasian" || people == "asian" {
      beginMeasuring(male)
    } else {
      status = "Choose Caucasian or Asian, then step on the scale."
    }
  }

  func choosePeople(_ value: String) {
    guard value == "caucasian" || value == "asian" else { return }
    people = value
    UserDefaults.standard.set(value, forKey: "people")
    guard signedIn, let male = profile?.male else { return }
    if session != nil {
      refreshBody()
    } else {
      beginMeasuring(male)
    }
  }

  private func beginMeasuring(_ male: Bool) {
    guard let profile else { return }
    session = ScaleSession(sexMale: male, heightCm: profile.heightCm ?? 170, age: profile.age ?? 30)
    reading = nil
    fat = "—"
    muscle = "—"
    water = "—"
    saved = false
    canUpload = false
    status = "Step on the scale."
    failed = false
    if measuring { return }
    measuring = true
    bluetooth.onStatus = { [weak self] text, failed in
      guard let self, self.signedIn else { return }
      self.status = text
      self.failed = failed
      if failed && text.hasPrefix("No ") {
        DispatchQueue.main.asyncAfter(deadline: .now() + 1) { [weak self] in
          self?.bluetooth.connect()
        }
      }
    }
    bluetooth.onPacket = { [weak self] bytes in
      self?.onPacket(bytes)
    }
    bluetooth.onDisconnect = { [weak self] in
      self?.scheduleReconnect()
    }
    bluetooth.prepare()
    bluetooth.connect()
    timer?.invalidate()
    timer = Timer.scheduledTimer(withTimeInterval: 0.2, repeats: true) { [weak self] _ in
      guard let self, let session = self.session else { return }
      for frame in session.pollWrites() { self.bluetooth.write(frame) }
    }
  }

  private func onPacket(_ bytes: [UInt8]) {
    guard let session else { return }
    for frame in session.ingest(bytes) { bluetooth.write(frame) }
    if session.lockedKg == nil {
      armed = true
    } else if armed {
      armed = false
      saved = false
      reading = nil
      heart = "—"
      celebrated = false
      measuredAt = Date()
    }
    if let kg = session.lockedKg ?? session.liveKg {
      weight = String(format: "%.1f kg", kg)
    }
    heart = session.heart.map { "\($0) bpm" } ?? (armed ? "—" : heart)
    refreshBody()
    let ready = canSave(session)
    if !celebrated && (reading != nil && session.impedance.complete || session.done && !session.fatRequested) {
      celebrated = true
      AudioServicesPlaySystemSound(kSystemSoundID_Vibrate)
    }
    if ready && !saved && !uploading { status = "Measurement complete." }
    else if !uploading && !failed && session.lockedKg == nil { status = "Step on the scale." }
    else if !saved && !uploading && !failed { status = "Measuring." }
    canUpload = ready
  }

  private func scheduleReconnect() {
    guard signedIn, !reconnecting else { return }
    reconnecting = true
    DispatchQueue.main.asyncAfter(deadline: .now() + 0.8) { [weak self] in
      guard let self else { return }
      self.reconnecting = false
      guard self.signedIn, let male = self.profile?.male else { return }
      self.session = ScaleSession(sexMale: male, heightCm: self.profile?.heightCm ?? 170, age: self.profile?.age ?? 30)
      self.armed = true
      self.celebrated = false
      self.bluetooth.connect()
    }
  }

  private func refreshBody() {
    guard let session else { return }
    if people == "caucasian" || people == "asian",
       let age = profile?.age, let height = profile?.heightCm, let male = profile?.male, let kg = session.lockedKg, session.impedance.complete {
      reading = BodyComposition.read(kg: kg, age: age, heightCm: height, male: male, caucasian: people == "caucasian", impedance: session.impedance)
    }
    fat = reading.map { String(format: "%.1f%%", $0.fatPercent) } ?? "—"
    muscle = reading.map { String(format: "%.1f%%", $0.musclePercent) } ?? "—"
    water = reading.map { String(format: "%.1f%%", $0.waterPercent) } ?? "—"
  }

  private func canSave(_ session: ScaleSession) -> Bool {
    guard let kg = session.lockedKg, kg >= 1, !uploading, !saved else { return false }
    if session.fatRequested && !session.impedance.complete && !session.fatAcked { return false }
    return session.done || session.stable
  }

  private func fail(_ message: String) {
    signedIn = false
    measuring = false
    status = message
    failed = true
    needsRetry = true
    started = false
  }
}

struct ScaleScreen: View {
  @StateObject private var model = ScaleModel()

  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(alignment: .leading, spacing: 20) {
          if model.opened {
            healthCard
            Picker("People", selection: Binding(
              get: { model.people },
              set: { model.choosePeople($0) }
            )) {
              Text("Caucasian").tag("caucasian")
              Text("Asian").tag("asian")
            }
            .pickerStyle(.segmented)
          }
          Text(model.status)
            .font(.body)
            .foregroundStyle(model.failed ? Color.red : Color.primary)
          Text(model.weight)
            .font(.system(size: 48))
            .monospacedDigit()
          Text("Weight")
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(.secondary)
          Divider()
          metric("Body fat", model.fat)
          metric("Muscle", model.muscle)
          metric("Water", model.water)
          metric("Heart rate", model.heart)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 20)
        .padding(.bottom, 12)
      }
      .navigationTitle("Fityoub Scale")
      .safeAreaInset(edge: .bottom) {
        VStack(spacing: 8) {
          if model.needsRetry {
            Button("Try again") { model.retry() }
              .buttonStyle(.bordered)
              .frame(maxWidth: .infinity)
          }
          Button(uploadTitle) { model.upload() }
            .buttonStyle(.borderedProminent)
            .frame(maxWidth: .infinity)
            .disabled(!model.canUpload || model.uploading || model.saved)
        }
        .padding(.horizontal, 20)
        .padding(.bottom, 12)
      }
    }
    .onAppear { model.start() }
  }

  private var uploadTitle: String {
    if model.saved { return "Saved" }
    if model.uploading { return "Uploading" }
    return "Upload to Apple Health"
  }

  private var healthCard: some View {
    VStack(alignment: .leading, spacing: 10) {
      Text("Apple Health")
        .font(.subheadline.weight(.semibold))
        .foregroundStyle(Color.accentColor)
      healthRow("Age", model.age)
      healthRow("Height", model.height)
      healthRow("Sex", model.sex)
      healthRow("Last weight", model.lastWeight)
    }
    .padding(16)
    .frame(maxWidth: .infinity, alignment: .leading)
    .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 20, style: .continuous))
  }

  private func healthRow(_ label: String, _ value: String) -> some View {
    HStack {
      Text(label)
        .foregroundStyle(.secondary)
      Spacer()
      Text(value)
        .font(.headline)
        .monospacedDigit()
    }
  }

  private func metric(_ label: String, _ value: String) -> some View {
    HStack {
      Text(label)
      Spacer()
      Text(value)
        .monospacedDigit()
        .foregroundStyle(.secondary)
    }
    .font(.body)
  }
}
