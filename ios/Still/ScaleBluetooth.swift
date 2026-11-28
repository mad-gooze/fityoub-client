import CoreBluetooth
import Foundation

final class ScaleBluetooth: NSObject, CBCentralManagerDelegate, CBPeripheralDelegate {
  var onPacket: (([UInt8]) -> Void)?
  var onStatus: ((String, Bool) -> Void)?
  var onDevice: ((String) -> Void)?
  var onDisconnect: (() -> Void)?

  private var central: CBCentralManager?
  private var peripheral: CBPeripheral?
  private var writeChar: CBCharacteristic?
  private var writeQueue: [Data] = []
  private var writing = false
  private var connectRequested = false
  private var scanTimer: Timer?

  private let service = CBUUID(string: "FEE0")
  private let writeUUID = CBUUID(string: "FEE2")
  private let notifyUUID = CBUUID(string: "FEE4")

  func prepare() {
    if central == nil {
      central = CBCentralManager(delegate: self, queue: .main)
    }
  }

  func connect() {
    connectRequested = true
    guard let central else { return }
    guard central.state == .poweredOn else {
      reportPower(central.state)
      return
    }
    startScan()
  }

  func write(_ bytes: [UInt8]) {
    writeQueue.append(Data(bytes))
    pump()
  }

  func centralManagerDidUpdateState(_ central: CBCentralManager) {
    guard connectRequested else { return }
    if central.state == .poweredOn {
      startScan()
    } else {
      reportPower(central.state)
    }
  }

  func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral, advertisementData: [String: Any], rssi RSSI: NSNumber) {
    let advertised = advertisementData[CBAdvertisementDataLocalNameKey] as? String
    let name = peripheral.name ?? advertised ?? ""
    if !name.isEmpty && !name.hasPrefix("IVC") { return }
    self.peripheral = peripheral
    central.stopScan()
    scanTimer?.invalidate()
    onDevice?(name)
    onStatus?("Connecting to the scale.", false)
    central.connect(peripheral, options: nil)
  }

  func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
    peripheral.delegate = self
    onStatus?("Connected. Step on when the scale is awake.", false)
    peripheral.discoverServices([service])
  }

  func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
    onStatus?(error?.localizedDescription ?? "The scale did not accept the connection.", true)
  }

  func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
    writeChar = nil
    writing = false
    writeQueue.removeAll()
    onDisconnect?()
  }

  func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
    if let error {
      onStatus?(error.localizedDescription, true)
      return
    }
    guard let found = peripheral.services?.first(where: { $0.uuid == service }) else {
      onStatus?("The scale did not offer its weight service.", true)
      return
    }
    peripheral.discoverCharacteristics([writeUUID, notifyUUID], for: found)
  }

  func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
    if let error {
      onStatus?(error.localizedDescription, true)
      return
    }
    let chars = service.characteristics ?? []
    writeChar = chars.first { $0.uuid == writeUUID }
    guard let notify = chars.first(where: { $0.uuid == notifyUUID }), writeChar != nil else {
      onStatus?("The scale did not offer the expected characteristics.", true)
      return
    }
    peripheral.setNotifyValue(true, for: notify)
    pump()
  }

  func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
    guard error == nil, let value = characteristic.value else { return }
    onPacket?(Array(value))
  }

  func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
    writing = false
    if !writeQueue.isEmpty { writeQueue.removeFirst() }
    if let error {
      onStatus?(error.localizedDescription, false)
    }
    pump()
  }

  private func startScan() {
    guard let central, central.state == .poweredOn else { return }
    central.scanForPeripherals(withServices: [service], options: nil)
    onStatus?("Looking for the scale. Stay on it if the screen is still blank.", false)
    scanTimer?.invalidate()
    scanTimer = Timer.scheduledTimer(withTimeInterval: 25, repeats: false) { [weak self] _ in
      guard let self, self.writeChar == nil, self.peripheral?.state != .connected else { return }
      self.central?.stopScan()
      self.onStatus?("No IVC scale found. Step on it so it wakes up, then try again.", true)
    }
  }

  private func pump() {
    guard !writing, let peripheral, let writeChar, let next = writeQueue.first else { return }
    writing = true
    let type: CBCharacteristicWriteType = writeChar.properties.contains(.write) ? .withResponse : .withoutResponse
    peripheral.writeValue(next, for: writeChar, type: type)
    if type == .withoutResponse {
      writing = false
      writeQueue.removeFirst()
      pump()
    }
  }

  private func reportPower(_ state: CBManagerState) {
    let text: String
    switch state {
    case .poweredOff: text = "Turn Bluetooth on to find the scale."
    case .unauthorized: text = "Allow Bluetooth for Still in Settings."
    case .unsupported: text = "This iPhone cannot use Bluetooth Low Energy."
    default: return
    }
    onStatus?(text, true)
  }
}
