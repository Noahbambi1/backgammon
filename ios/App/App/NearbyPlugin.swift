import Foundation
import UIKit
import Capacitor
import CoreBluetooth

/// Nearby play over Bluetooth LE. The host phone is a GATT peripheral that advertises a "table" with
/// the player's name; the joining phone is a central that scans, connects and subscribes. Messages are
/// UTF-8 strings split into chunks of one flag byte (1 = last chunk) plus payload. The JS side is
/// js/nearby.js; the Android twin is NearbyPlugin.java.
@objc(NearbyPlugin)
public class NearbyPlugin: CAPPlugin, CAPBridgedPlugin, CBPeripheralManagerDelegate, CBCentralManagerDelegate, CBPeripheralDelegate {
    public let identifier = "NearbyPlugin"
    public let jsName = "Nearby"
    public let pluginMethods: [CAPPluginMethod] = [
        CAPPluginMethod(name: "state", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "host", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "scan", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "stopScan", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "connect", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "send", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "stop", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "keepAwake", returnType: CAPPluginReturnPromise),
    ]

    static let serviceUUID = CBUUID(string: "2F13836F-FEAE-46C5-BA30-DDB58D318613")
    static let toHostUUID = CBUUID(string: "2B553C67-6CA3-4328-8A19-B70F1F9F4FC9")   // guest writes
    static let toGuestUUID = CBUUID(string: "CB96FABE-4667-4D93-B022-F10D6F0E9BE2")  // host notifies

    private var central: CBCentralManager?
    private var pm: CBPeripheralManager?
    private var stateCalls: [CAPPluginCall] = []

    // host side
    private var hostName: String?
    private var hostCall: CAPPluginCall?
    private var notifyChar: CBMutableCharacteristic?
    private var guest: CBCentral?
    private var outQueue: [Data] = []

    // guest side
    private var wantScan = false
    private var scanCall: CAPPluginCall?
    private var seen: [UUID: CBPeripheral] = [:]
    private var target: CBPeripheral?
    private var writeChar: CBCharacteristic?
    private var writeQueue: [Data] = []
    private var writing = false
    private var ready = false

    private var inBuf = Data()

    // MARK: - JS methods

    @objc func state(_ call: CAPPluginCall) {
        DispatchQueue.main.async {
            let c = self.ensureCentral()
            if c.state == .unknown || c.state == .resetting { self.stateCalls.append(call) }
            else { call.resolve(["state": Self.name(c.state)]) }
        }
    }

    @objc func host(_ call: CAPPluginCall) {
        let name = String((call.getString("name") ?? "Player").prefix(20))
        DispatchQueue.main.async {
            self.stopAll()
            self.hostName = name
            self.hostCall = call
            let p = self.ensurePM()
            if p.state == .poweredOn { self.startHosting() }
            else if p.state != .unknown && p.state != .resetting { self.failHost(p.state) }
        }
    }

    @objc func scan(_ call: CAPPluginCall) {
        DispatchQueue.main.async {
            self.wantScan = true
            let c = self.ensureCentral()
            if c.state == .poweredOn { self.startScanning(); call.resolve() }
            else if c.state == .unknown || c.state == .resetting { self.scanCall = call }
            else { call.reject("Bluetooth is " + Self.name(c.state), Self.name(c.state)) }
        }
    }

    @objc func stopScan(_ call: CAPPluginCall) {
        DispatchQueue.main.async { self.wantScan = false; self.central?.stopScan(); call.resolve() }
    }

    @objc func connect(_ call: CAPPluginCall) {
        guard let idStr = call.getString("id"), let id = UUID(uuidString: idStr) else { call.reject("missing id"); return }
        DispatchQueue.main.async {
            let c = self.ensureCentral()
            guard c.state == .poweredOn else { call.reject("Bluetooth is " + Self.name(c.state), Self.name(c.state)); return }
            guard let p = self.seen[id] ?? c.retrievePeripherals(withIdentifiers: [id]).first else { call.reject("That table is no longer in range"); return }
            if self.target === p && p.state == .connected && self.ready { self.emit("connected", ["id": idStr]); call.resolve(); return }
            self.target = p
            p.delegate = self
            if p.state != .connecting { c.connect(p, options: nil) }
            call.resolve()
        }
    }

    @objc func send(_ call: CAPPluginCall) {
        guard let s = call.getString("data"), let data = s.data(using: .utf8) else { call.reject("missing data"); return }
        DispatchQueue.main.async {
            if let g = self.guest, let _ = self.notifyChar {
                self.outQueue.append(contentsOf: Self.chunks(data, max(19, min(g.maximumUpdateValueLength, 512) - 1)))
                self.flushOut()
                call.resolve()
            } else if let p = self.target, self.ready, self.writeChar != nil {
                self.writeQueue.append(contentsOf: Self.chunks(data, max(19, min(p.maximumWriteValueLength(for: .withResponse), 512) - 1)))
                self.pumpWrite()
                call.resolve()
            } else {
                call.reject("not connected")
            }
        }
    }

    @objc func stop(_ call: CAPPluginCall) {
        DispatchQueue.main.async { self.stopAll(); call.resolve() }
    }

    @objc func keepAwake(_ call: CAPPluginCall) {
        let on = call.getBool("on") ?? false
        DispatchQueue.main.async { UIApplication.shared.isIdleTimerDisabled = on; call.resolve() }
    }

    // MARK: - helpers

    private func ensureCentral() -> CBCentralManager {
        if let c = central { return c }
        let c = CBCentralManager(delegate: self, queue: DispatchQueue.main)
        central = c
        return c
    }

    private func ensurePM() -> CBPeripheralManager {
        if let p = pm { return p }
        let p = CBPeripheralManager(delegate: self, queue: DispatchQueue.main)
        pm = p
        return p
    }

    private static func name(_ s: CBManagerState) -> String {
        switch s {
        case .poweredOn: return "on"
        case .poweredOff: return "off"
        case .unauthorized: return "unauthorized"
        case .unsupported: return "unsupported"
        default: return "unknown"
        }
    }

    private static func chunks(_ data: Data, _ size: Int) -> [Data] {
        var out: [Data] = []
        var i = 0
        repeat {
            let end = min(i + size, data.count)
            var c = Data([end >= data.count ? 1 : 0])
            c.append(data.subdata(in: i..<end))
            out.append(c)
            i = end
        } while i < data.count
        return out
    }

    private func receive(_ chunk: Data) {
        guard let flag = chunk.first else { return }
        inBuf.append(chunk.dropFirst())
        if flag == 1 {
            let s = String(data: inBuf, encoding: .utf8) ?? ""
            inBuf = Data()
            emit("message", ["data": s])
        }
    }

    private func emit(_ event: String, _ data: [String: Any]) { notifyListeners(event, data: data) }

    private func stopAll() {
        if let p = pm { if p.isAdvertising { p.stopAdvertising() }; p.removeAllServices() }
        guest = nil; notifyChar = nil; outQueue = []; hostName = nil
        if let h = hostCall { h.reject("stopped"); hostCall = nil }
        wantScan = false; central?.stopScan()
        if let t = target { central?.cancelPeripheralConnection(t) }
        target = nil; writeChar = nil; writeQueue = []; writing = false; ready = false
        inBuf = Data()
    }

    private func failHost(_ s: CBManagerState) {
        if let h = hostCall { h.reject("Bluetooth is " + Self.name(s), Self.name(s)); hostCall = nil }
    }

    // MARK: - host (peripheral)

    private func startHosting() {
        guard let p = pm, let _ = hostName else { return }
        p.removeAllServices()
        let toHost = CBMutableCharacteristic(type: Self.toHostUUID, properties: [.write], value: nil, permissions: [.writeable])
        let toGuest = CBMutableCharacteristic(type: Self.toGuestUUID, properties: [.notify], value: nil, permissions: [.readable])
        let svc = CBMutableService(type: Self.serviceUUID, primary: true)
        svc.characteristics = [toHost, toGuest]
        notifyChar = toGuest
        p.add(svc)
    }

    private func flushOut() {
        guard let p = pm, let ch = notifyChar, let g = guest else { return }
        while let next = outQueue.first {
            if p.updateValue(next, for: ch, onSubscribedCentrals: [g]) { outQueue.removeFirst() } else { break }
        }
    }

    public func peripheralManagerDidUpdateState(_ peripheral: CBPeripheralManager) {
        emit("state", ["state": Self.name(peripheral.state)])
        if peripheral.state == .poweredOn { if hostCall != nil || hostName != nil { startHosting() } }
        else if peripheral.state != .unknown && peripheral.state != .resetting {
            failHost(peripheral.state)
            if guest != nil { guest = nil; emit("disconnected", ["reason": "Bluetooth " + Self.name(peripheral.state)]) }
        }
    }

    public func peripheralManager(_ peripheral: CBPeripheralManager, didAdd service: CBService, error: Error?) {
        if let e = error { hostCall?.reject(e.localizedDescription); hostCall = nil; return }
        peripheral.startAdvertising([CBAdvertisementDataLocalNameKey: hostName ?? "Player", CBAdvertisementDataServiceUUIDsKey: [Self.serviceUUID]])
    }

    public func peripheralManagerDidStartAdvertising(_ peripheral: CBPeripheralManager, error: Error?) {
        guard let h = hostCall else { return }
        hostCall = nil
        if let e = error { h.reject(e.localizedDescription) } else { h.resolve() }
    }

    public func peripheralManager(_ peripheral: CBPeripheralManager, central: CBCentral, didSubscribeTo characteristic: CBCharacteristic) {
        guest = central; outQueue = []; inBuf = Data()
        peripheral.setDesiredConnectionLatency(.low, for: central)
        emit("connected", ["id": central.identifier.uuidString])
    }

    public func peripheralManager(_ peripheral: CBPeripheralManager, central: CBCentral, didUnsubscribeFrom characteristic: CBCharacteristic) {
        if guest?.identifier == central.identifier {
            guest = nil; outQueue = []
            emit("disconnected", ["id": central.identifier.uuidString, "reason": "unsubscribed"])
        }
    }

    public func peripheralManager(_ peripheral: CBPeripheralManager, didReceiveWrite requests: [CBATTRequest]) {
        for r in requests where r.characteristic.uuid == Self.toHostUUID {
            if let v = r.value { receive(v) }
        }
        if let first = requests.first { peripheral.respond(to: first, withResult: .success) }
    }

    public func peripheralManagerIsReady(toUpdateSubscribers peripheral: CBPeripheralManager) { flushOut() }

    // MARK: - guest (central)

    private func startScanning() {
        central?.scanForPeripherals(withServices: [Self.serviceUUID], options: [CBCentralManagerScanOptionAllowDuplicatesKey: true])
    }

    public func centralManagerDidUpdateState(_ c: CBCentralManager) {
        let s = Self.name(c.state)
        emit("state", ["state": s])
        if c.state != .unknown && c.state != .resetting {
            stateCalls.forEach { $0.resolve(["state": s]) }; stateCalls = []
        }
        if c.state == .poweredOn {
            if wantScan { startScanning() }
            scanCall?.resolve(); scanCall = nil
        } else if c.state != .unknown && c.state != .resetting {
            scanCall?.reject("Bluetooth is " + s, s); scanCall = nil
            if ready { ready = false; emit("disconnected", ["reason": "Bluetooth " + s]) }
        }
    }

    public func centralManager(_ c: CBCentralManager, didDiscover p: CBPeripheral, advertisementData: [String: Any], rssi RSSI: NSNumber) {
        seen[p.identifier] = p
        var name = advertisementData[CBAdvertisementDataLocalNameKey] as? String
        if name == nil, let m = advertisementData[CBAdvertisementDataManufacturerDataKey] as? Data, m.count > 2, m[0] == 0xFF, m[1] == 0xFF {
            name = String(data: m.subdata(in: 2..<m.count), encoding: .utf8)
        }
        emit("found", ["id": p.identifier.uuidString, "name": name ?? p.name ?? "Player", "rssi": RSSI.intValue])
    }

    public func centralManager(_ c: CBCentralManager, didConnect p: CBPeripheral) {
        p.discoverServices([Self.serviceUUID])
    }

    public func centralManager(_ c: CBCentralManager, didFailToConnect p: CBPeripheral, error: Error?) {
        if p === target { emit("disconnected", ["id": p.identifier.uuidString, "reason": error?.localizedDescription ?? "failed"]) }
    }

    public func centralManager(_ c: CBCentralManager, didDisconnectPeripheral p: CBPeripheral, error: Error?) {
        guard p === target else { return }
        ready = false; writeChar = nil; writeQueue = []; writing = false; inBuf = Data()
        emit("disconnected", ["id": p.identifier.uuidString, "reason": error?.localizedDescription ?? "disconnected"])
    }

    public func peripheral(_ p: CBPeripheral, didDiscoverServices error: Error?) {
        guard let s = p.services?.first(where: { $0.uuid == Self.serviceUUID }) else { central?.cancelPeripheralConnection(p); return }
        p.discoverCharacteristics([Self.toHostUUID, Self.toGuestUUID], for: s)
    }

    public func peripheral(_ p: CBPeripheral, didDiscoverCharacteristicsFor s: CBService, error: Error?) {
        writeChar = s.characteristics?.first(where: { $0.uuid == Self.toHostUUID })
        if let n = s.characteristics?.first(where: { $0.uuid == Self.toGuestUUID }), writeChar != nil { p.setNotifyValue(true, for: n) }
        else { central?.cancelPeripheralConnection(p) }
    }

    public func peripheral(_ p: CBPeripheral, didUpdateNotificationStateFor ch: CBCharacteristic, error: Error?) {
        guard ch.uuid == Self.toGuestUUID else { return }
        if ch.isNotifying && error == nil {
            ready = true; writeQueue = []; writing = false; inBuf = Data()
            emit("connected", ["id": p.identifier.uuidString])
        } else { central?.cancelPeripheralConnection(p) }
    }

    public func peripheral(_ p: CBPeripheral, didUpdateValueFor ch: CBCharacteristic, error: Error?) {
        if ch.uuid == Self.toGuestUUID, let v = ch.value { receive(v) }
    }

    private func pumpWrite() {
        guard !writing, ready, let p = target, let ch = writeChar, let next = writeQueue.first else { return }
        writing = true
        writeQueue.removeFirst()
        p.writeValue(next, for: ch, type: .withResponse)
    }

    public func peripheral(_ p: CBPeripheral, didWriteValueFor ch: CBCharacteristic, error: Error?) {
        writing = false
        pumpWrite()
    }
}
