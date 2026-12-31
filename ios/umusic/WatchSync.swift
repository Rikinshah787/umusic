import CommonCrypto
import CryptoKit
import Foundation
import Network
import Observation

/// What the two apps tell each other. The watch's copy of this format is in Sync.kt.
struct SyncState: Codable, Sendable {
    var version = 1
    var likes: [String: Like]
    var now: NowPlaying?
    /// When this device last took over the other one's song, in milliseconds since 1970.
    var tookOver: Int64
}

/// Whether a song is a favourite, and when that was decided. The newest decision wins.
struct Like: Codable, Sendable, Equatable {
    var on: Bool
    var at: Int64
}

struct NowPlaying: Codable, Sendable, Equatable {
    var id: String
    var title: String
    var artist: String
    /// Seconds into the song.
    var position: Double
    var playing: Bool
}

extension Date {
    var milliseconds: Int64 { Int64(timeIntervalSince1970 * 1000) }
}

/// Encrypts messages with a key made from the code the user types on the watch.
/// A message is a 4-byte length, then AES-GCM's nonce, ciphertext and tag.
struct SyncCipher: Sendable {
    private let key: SymmetricKey

    /// Slow on purpose, so a recorded message can't be used to guess the short code.
    init(code: String) {
        var bytes = [UInt8](repeating: 0, count: 32)
        let salt = Array("umusic-sync-1".utf8)
        CCKeyDerivationPBKDF(
            CCPBKDFAlgorithm(kCCPBKDF2), code, code.utf8.count, salt, salt.count,
            CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256), 200_000, &bytes, bytes.count)
        key = SymmetricKey(data: bytes)
    }

    func seal(_ state: SyncState) throws -> Data {
        let box = try AES.GCM.seal(try JSONEncoder().encode(state), using: key).combined!
        return withUnsafeBytes(of: UInt32(box.count).bigEndian) { Data($0) } + box
    }

    func open(_ box: Data) throws -> SyncState {
        try JSONDecoder().decode(SyncState.self, from: AES.GCM.open(.init(combined: box), using: key))
    }
}

/// Answers the watch app over the local Wi-Fi or Bluetooth. The watch calls every few seconds while it is in use.
@MainActor
@Observable
final class WatchSync {
    /// The code to type on the watch, or nil while syncing is off.
    private(set) var code: String?
    private(set) var lastSeen: Date?
    /// Why the watch can't reach this iPhone, when neither Wi-Fi nor Bluetooth works.
    var problem: String? { bluetoothReady ? nil : wifiProblem }
    private var wifiProblem: String?
    private var bluetoothReady = false
    private(set) var watchNow: NowPlaying?

    @ObservationIgnored private let library: Library
    @ObservationIgnored private let player: Player
    @ObservationIgnored private var cipher: SyncCipher?
    @ObservationIgnored private var listener: NWListener?
    @ObservationIgnored private let bluetooth = BluetoothLink()
    @ObservationIgnored private var tookOver: Int64 = 0
    @ObservationIgnored private var handledTakeover = Date.now.milliseconds
    @ObservationIgnored private var blockedUntil = Date.distantPast

    private static let codeKey = "watchCode"
    private static let maxMessage = 1_000_000

    init(library: Library, player: Player) {
        self.library = library
        self.player = player
        code = UserDefaults.standard.string(forKey: Self.codeKey)
        bluetooth.readyChanged = { [weak self] in self?.bluetoothReady = $0 }
        bluetooth.answer = { [weak self] box in
            guard let self, let cipher, Date.now > blockedUntil else { return nil }
            // An empty message tells the watch that its code is wrong.
            return reply(to: box, with: cipher) ?? Data(count: 4)
        }
    }

    /// The watch counts as connected if it called in the last 20 seconds.
    func isConnected(at date: Date) -> Bool { lastSeen.map { date.timeIntervalSince($0) < 20 } ?? false }

    func turnOn() {
        let new = String(format: "%08d", Int.random(in: 0..<100_000_000))
        UserDefaults.standard.set(new, forKey: Self.codeKey)
        code = new
        cipher = nil
        start()
    }

    func turnOff() {
        UserDefaults.standard.removeObject(forKey: Self.codeKey)
        code = nil
        cipher = nil
        lastSeen = nil
        watchNow = nil
        listener?.cancel()
        listener = nil
        bluetooth.stop()
    }

    /// Safe to call often. iOS stops the listener in the background, so this runs each time the app opens.
    func start() {
        guard let code else { return }
        Task {
            if cipher == nil {
                let made = await Task.detached { SyncCipher(code: code) }.value
                guard self.code == code else { return }
                cipher = made
            }
            if listener == nil { listen() }
            bluetooth.start()
        }
    }

    /// Continues the watch's song here. The watch pauses when it next calls.
    func takeOver() {
        guard let song = watchNow else { return }
        let elapsed = song.playing ? Date.now.timeIntervalSince(lastSeen ?? .now) : 0
        tookOver = Date.now.milliseconds
        watchNow = nil
        player.play(
            [Track(id: song.id, title: song.title, artist: song.artist, duration: 0,
                   artworkURL: Engine.cover(id: song.id), fileURL: nil)],
            from: song.position + elapsed)
    }

    // MARK: Network

    private func listen() {
        do {
            let new = try NWListener(using: .tcp)
            new.service = NWListener.Service(name: "umusic", type: "_umusic._tcp")
            new.stateUpdateHandler = { [weak self, weak new] state in
                MainActor.assumeIsolated {
                    guard let self, let new, self.listener === new else { return }
                    switch state {
                    case .ready: self.wifiProblem = nil
                    case .waiting(let error), .failed(let error):
                        self.wifiProblem = "Can't be reached on this Wi-Fi: \(error.localizedDescription)"
                        new.cancel()
                    case .cancelled: self.listener = nil
                    default: break
                    }
                }
            }
            new.newConnectionHandler = { [weak self] connection in
                MainActor.assumeIsolated { self?.answer(connection) }
            }
            listener = new
            new.start(queue: .main)
        } catch {
            wifiProblem = "Can't be reached on this Wi-Fi: \(error.localizedDescription)"
        }
    }

    private func answer(_ connection: NWConnection) {
        // After a wrong code, everyone waits a second. That makes guessing the code hopeless.
        guard let cipher, Date.now > blockedUntil else { return connection.cancel() }
        connection.start(queue: .main)
        DispatchQueue.main.asyncAfter(deadline: .now() + 10) { connection.cancel() }
        connection.receive(minimumIncompleteLength: 4, maximumLength: 4) { [weak self] header, _, _, _ in
            guard let header, header.count == 4 else { return connection.cancel() }
            let length = header.reduce(0) { $0 << 8 | Int($1) }
            guard (28...Self.maxMessage).contains(length) else { return connection.cancel() }
            connection.receive(minimumIncompleteLength: length, maximumLength: length) { [weak self] box, _, _, _ in
                MainActor.assumeIsolated {
                    guard let self, let box, box.count == length else { return connection.cancel() }
                    guard let reply = self.reply(to: box, with: cipher) else { return connection.cancel() }
                    connection.send(content: reply, completion: .contentProcessed { _ in connection.cancel() })
                }
            }
        }
    }

    /// Takes in the watch's state and returns ours, or nil when the watch used a different code.
    private func reply(to box: Data, with cipher: SyncCipher) -> Data? {
        guard let theirs = try? cipher.open(box) else {
            blockedUntil = .now + 1
            return nil
        }
        apply(theirs)
        return try? cipher.seal(state)
    }

    private var state: SyncState {
        var now: NowPlaying?
        if let track = player.current, !track.isLocal {
            now = NowPlaying(id: track.id, title: track.title, artist: track.artist,
                             position: player.position, playing: player.isPlaying)
        }
        return SyncState(likes: library.sharedLikes, now: now, tookOver: tookOver)
    }

    private func apply(_ theirs: SyncState) {
        lastSeen = .now
        watchNow = theirs.now.flatMap { Engine.isVideoID($0.id) ? $0 : nil }
        library.merge(theirs.likes)
        if theirs.tookOver > handledTakeover {
            handledTakeover = theirs.tookOver
            if theirs.tookOver > player.startedAt { player.pause() }
        }
    }
}
