import CoreBluetooth
import Foundation

/// Lets the watch app reach this iPhone over Bluetooth, without Wi-Fi and without pairing in Settings.
/// The watch finds the service, reads the channel's number from the advertised name ("u" and the number),
/// and opens that channel. It stays open, because iOS stops advertising to other brands once umusic is in the background.
@MainActor
final class BluetoothLink: NSObject {
    /// Turns the watch's message into the reply, or nil to hang up.
    var answer: ((Data) -> Data?)?
    var readyChanged: ((Bool) -> Void)?

    /// The watch's copy is in Sync.kt.
    private static let service = CBUUID(string: "7E1B6C5A-3F0D-4C58-9B1E-2A6D75A1C0E4")
    private static let maxMessage = 1_000_000

    private var manager: CBPeripheralManager?
    private var number: CBL2CAPPSM?
    private var watch: Watch?

    /// An open channel, with what has arrived and what still has to be sent.
    private final class Watch {
        let channel: CBL2CAPChannel
        var received = Data()
        var unsent = Data()
        init(_ channel: CBL2CAPChannel) { self.channel = channel }
    }

    /// Safe to call often. The first time, iOS asks the user to allow Bluetooth.
    func start() {
        if let manager { advertise(manager) } else { manager = CBPeripheralManager(delegate: self, queue: .main) }
    }

    func stop() {
        hangUp()
        manager?.stopAdvertising()
        if let number { manager?.unpublishL2CAPChannel(number) }
        manager?.delegate = nil
        manager = nil
        number = nil
        readyChanged?(false)
    }

    private func advertise(_ manager: CBPeripheralManager) {
        guard manager.state == .poweredOn, let number, !manager.isAdvertising else { return }
        manager.startAdvertising([
            CBAdvertisementDataServiceUUIDsKey: [Self.service],
            CBAdvertisementDataLocalNameKey: "u\(number)",
        ])
    }

    private func hangUp() {
        guard let watch else { return }
        self.watch = nil
        for stream in [watch.channel.inputStream, watch.channel.outputStream] as [Foundation.Stream?] {
            stream?.delegate = nil
            stream?.close()
            stream?.remove(from: .main, forMode: .common)
        }
    }

    private func receive() {
        guard let watch, let input = watch.channel.inputStream else { return }
        var buffer = [UInt8](repeating: 0, count: 4096)
        while input.hasBytesAvailable {
            let count = input.read(&buffer, maxLength: buffer.count)
            guard count > 0 else { return hangUp() }
            watch.received.append(contentsOf: buffer[..<count])
        }
        while watch.received.count >= 4 {
            let length = watch.received.prefix(4).reduce(0) { $0 << 8 | Int($1) }
            guard (28...Self.maxMessage).contains(length) else { return hangUp() }
            guard watch.received.count >= 4 + length else { return }
            let box = Data(watch.received.dropFirst(4).prefix(length))
            watch.received = Data(watch.received.dropFirst(4 + length))
            guard let reply = answer?(box) else { return hangUp() }
            watch.unsent.append(reply)
            send()
        }
    }

    private func send() {
        guard let watch, let output = watch.channel.outputStream else { return }
        while !watch.unsent.isEmpty, output.hasSpaceAvailable {
            let count = watch.unsent.withUnsafeBytes {
                output.write($0.bindMemory(to: UInt8.self).baseAddress!, maxLength: watch.unsent.count)
            }
            guard count > 0 else { return hangUp() }
            watch.unsent = Data(watch.unsent.dropFirst(count))
        }
    }
}

// The manager and the streams both report on the main queue.
extension BluetoothLink: CBPeripheralManagerDelegate, StreamDelegate {
    nonisolated func peripheralManagerDidUpdateState(_ manager: CBPeripheralManager) {
        MainActor.assumeIsolated {
            number = nil
            guard manager.state == .poweredOn else {
                hangUp()
                readyChanged?(false)
                return
            }
            // Messages are already encrypted with the code, so the two devices needn't be paired.
            manager.publishL2CAPChannel(withEncryption: false)
        }
    }

    nonisolated func peripheralManager(
        _ manager: CBPeripheralManager, didPublishL2CAPChannel number: CBL2CAPPSM, error: Error?
    ) {
        MainActor.assumeIsolated {
            guard error == nil else { return }
            self.number = number
            manager.stopAdvertising()
            advertise(manager)
        }
    }

    nonisolated func peripheralManagerDidStartAdvertising(_ manager: CBPeripheralManager, error: Error?) {
        MainActor.assumeIsolated { readyChanged?(error == nil) }
    }

    nonisolated func peripheralManager(_ manager: CBPeripheralManager, didOpen channel: CBL2CAPChannel?, error: Error?) {
        MainActor.assumeIsolated {
            guard let channel else { return }
            hangUp()
            watch = Watch(channel)
            for stream in [channel.inputStream, channel.outputStream] as [Foundation.Stream?] {
                stream?.delegate = self
                stream?.schedule(in: .main, forMode: .common)
                stream?.open()
            }
        }
    }

    nonisolated func stream(_ stream: Foundation.Stream, handle event: Foundation.Stream.Event) {
        MainActor.assumeIsolated {
            switch event {
            case .hasBytesAvailable: receive()
            case .hasSpaceAvailable: send()
            case .endEncountered, .errorOccurred: hangUp()
            default: break
            }
        }
    }
}
