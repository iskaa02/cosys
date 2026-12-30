import IOBluetooth

/// Says when a Bluetooth device connects to or disconnects from this Mac, so nothing has to poll for it.
@MainActor
final class HeadsetWatcher: NSObject {
    private let changed: @MainActor () -> Void
    private var connect: IOBluetoothUserNotification?
    private var disconnects: [String: IOBluetoothUserNotification] = [:]

    init(changed: @escaping @MainActor () -> Void) {
        self.changed = changed
        super.init()
        register()
    }

    /// Registering fails while Bluetooth is off, so this is called again now and then until it works.
    func register() {
        guard connect == nil else { return }
        // Also reports the devices that are already connected.
        connect = IOBluetoothDevice.register(forConnectNotifications: self, selector: #selector(connected(_:device:)))
    }

    @objc private func connected(_ n: IOBluetoothUserNotification, device: IOBluetoothDevice) {
        if let a = device.addressString {
            disconnects[a]?.unregister()
            disconnects[a] = device.register(forDisconnectNotification: self, selector: #selector(disconnected(_:device:)))
        }
        report()
    }

    @objc private func disconnected(_ n: IOBluetoothUserNotification, device: IOBluetoothDevice) {
        n.unregister()
        if let a = device.addressString { disconnects[a] = nil }
        report()
    }

    /// Again a moment later: isConnected() can lag behind the notification.
    private func report() {
        changed()
        Task { try? await Task.sleep(for: .seconds(1)); changed() }
    }
}
