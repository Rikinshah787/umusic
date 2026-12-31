import AVFoundation
import MediaPlayer
import Observation
import UIKit

/// Owns the queue and playback, including lock screen and headphone controls.
@MainActor
@Observable
final class Player {
    private(set) var queue: [Track] = []
    private(set) var index = 0
    private(set) var isPlaying = false
    private(set) var isLoading = false
    private(set) var position: Double = 0
    /// Length of the current song in seconds, or 0 until it is known.
    private(set) var duration: Double = 0
    private(set) var errorMessage: String?
    /// When the user last started playback, in milliseconds since 1970.
    private(set) var startedAt: Int64 = 0

    var current: Track? { queue.indices.contains(index) ? queue[index] : nil }
    var hasNext: Bool { index + 1 < queue.count }

    @ObservationIgnored private let player = AVPlayer()
    @ObservationIgnored private var statusObservation: NSKeyValueObservation?
    @ObservationIgnored private var resumeAfterInterruption = false
    @ObservationIgnored private var loading: Task<Void, Never>?
    /// The next song's address, looked up early because that can take ten seconds or more.
    @ObservationIgnored private var upcoming: (id: String, since: Date, address: Task<URL, Error>)?

    init() {
        // Long mixes come with a small video, which must not stop them when the screen locks.
        player.audiovisualBackgroundPlaybackPolicy = .continuesIfPossible
        observePlayback()
        observeInterruptions()
        registerRemoteCommands()
    }

    // MARK: Queue

    func play(_ tracks: [Track], startingAt start: Int = 0, from seconds: Double = 0) {
        guard tracks.indices.contains(start) else { return }
        queue = tracks
        index = start
        loadCurrent(from: seconds)
    }

    func addToQueue(_ track: Track) {
        if queue.isEmpty { play([track]) } else { queue.append(track) }
    }

    func next() {
        guard hasNext else { return }
        index += 1
        loadCurrent()
    }

    /// Restarts the track first, then steps back if it has only just begun.
    func previous() {
        if position > 3 || index == 0 {
            seek(to: 0)
        } else {
            index -= 1
            loadCurrent()
        }
    }

    // MARK: Transport

    func toggle() { isPlaying ? pause() : resume() }

    func resume() {
        guard current != nil else { return }
        startedAt = Date.now.milliseconds
        // Nothing is loaded after a failure, so look the song up again.
        if player.currentItem == nil, !isLoading { return loadCurrent(from: position) }
        do {
            try AVAudioSession.sharedInstance().setCategory(.playback, mode: .default)
            try AVAudioSession.sharedInstance().setActive(true)
        } catch {
            errorMessage = "Couldn't start audio: \(error.localizedDescription)"
            return
        }
        player.play()
        isPlaying = true
        updateNowPlaying()
    }

    func pause() {
        player.pause()
        isPlaying = false
        updateNowPlaying()
    }

    func seek(to seconds: Double) {
        position = seconds
        player.seek(to: CMTime(seconds: seconds, preferredTimescale: 600))
        updateNowPlaying()
    }

    // MARK: Internals

    private func loadCurrent(from start: Double = 0) {
        guard let track = current else { return }
        loading?.cancel()
        player.replaceCurrentItem(with: nil)
        errorMessage = nil
        position = start
        duration = track.duration
        startedAt = Date.now.milliseconds
        isLoading = true
        isPlaying = true
        updateNowPlaying()

        // Between songs nothing is playing, so iOS could suspend the app before the next address is found.
        let background = UIApplication.shared.beginBackgroundTask()
        loading = Task {
            defer { UIApplication.shared.endBackgroundTask(background) }
            do {
                let url = try await address(of: track)
                guard !Task.isCancelled else { return }
                begin(track, at: url, from: start)
            } catch {
                guard !Task.isCancelled else { return }
                playbackFailed(track, reason: error.localizedDescription)
            }
        }
    }

    private func address(of track: Track) async throws -> URL {
        if let file = track.fileURL { return file }
        // Addresses expire after a few hours, so an old one is looked up again.
        if let ready = upcoming, ready.id == track.id, ready.since.timeIntervalSinceNow > -3600,
           let url = try? await ready.address.value {
            return url
        }
        return try await Engine().audioURL(id: track.id)
    }

    private func prepareNext() {
        guard hasNext, !queue[index + 1].isLocal, upcoming?.id != queue[index + 1].id else { return }
        let id = queue[index + 1].id
        upcoming?.address.cancel()
        upcoming = (id, .now, Task { try await Engine().audioURL(id: id) })
    }

    private func begin(_ track: Track, at url: URL, from start: Double) {
        let item = AVPlayerItem(url: url)
        // AVPlayer can report YouTube audio as twice its real length. The address states the right one.
        if let stated = Engine.statedDuration(of: url), stated > 0 {
            duration = stated
            item.forwardPlaybackEndTime = CMTime(seconds: stated, preferredTimescale: 600)
        }
        statusObservation = item.observe(\.status) { [weak self] item, _ in
            guard item.status == .failed else { return }
            let reason = item.error?.localizedDescription ?? "unknown error"
            Task { @MainActor in self?.playbackFailed(track, reason: reason) }
        }
        player.replaceCurrentItem(with: item)
        if start > 0 { player.seek(to: CMTime(seconds: start, preferredTimescale: 600)) }
        isLoading = false
        // The user may have paused while the song was loading.
        if isPlaying { resume() }
        prepareNext()
    }

    private func playbackFailed(_ track: Track, reason: String) {
        guard track == current else { return }
        isLoading = false
        player.replaceCurrentItem(with: nil)
        pause()
        errorMessage = "Couldn't play \(track.title): \(reason)"
    }

    private func observePlayback() {
        let interval = CMTime(seconds: 0.5, preferredTimescale: 600)
        _ = player.addPeriodicTimeObserver(forInterval: interval, queue: .main) { [weak self] time in
            MainActor.assumeIsolated {
                guard let self, self.isPlaying, time.seconds.isFinite else { return }
                self.position = time.seconds
            }
        }
        NotificationCenter.default.addObserver(
            forName: AVPlayerItem.didPlayToEndTimeNotification, object: nil, queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self else { return }
                if self.hasNext { self.next() } else { self.pause(); self.seek(to: 0) }
            }
        }
    }

    private func observeInterruptions() {
        NotificationCenter.default.addObserver(
            forName: AVAudioSession.interruptionNotification, object: nil, queue: .main
        ) { [weak self] note in
            let type = (note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt)
                .flatMap(AVAudioSession.InterruptionType.init(rawValue:))
            let options = AVAudioSession.InterruptionOptions(
                rawValue: note.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0)
            MainActor.assumeIsolated {
                guard let self else { return }
                if type == .began {
                    self.resumeAfterInterruption = self.isPlaying
                    self.pause()
                } else if type == .ended, self.resumeAfterInterruption, options.contains(.shouldResume) {
                    self.resume()
                }
            }
        }
        // Unplugging headphones should pause rather than switch to the speaker.
        NotificationCenter.default.addObserver(
            forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main
        ) { [weak self] note in
            let reason = (note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt)
                .flatMap(AVAudioSession.RouteChangeReason.init(rawValue:))
            guard reason == .oldDeviceUnavailable else { return }
            MainActor.assumeIsolated { self?.pause() }
        }
    }

    private func registerRemoteCommands() {
        let center = MPRemoteCommandCenter.shared()
        func on(_ command: MPRemoteCommand, _ action: @escaping @MainActor (Player) -> Void) {
            command.addTarget { [weak self] _ in
                Task { @MainActor in if let self { action(self) } }
                return .success
            }
        }
        on(center.playCommand) { $0.resume() }
        on(center.pauseCommand) { $0.pause() }
        on(center.togglePlayPauseCommand) { $0.toggle() }
        on(center.nextTrackCommand) { $0.next() }
        on(center.previousTrackCommand) { $0.previous() }
        center.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let event = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            let target = event.positionTime
            Task { @MainActor in self?.seek(to: target) }
            return .success
        }
    }

    private func updateNowPlaying() {
        guard let track = current else {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            return
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = [
            MPMediaItemPropertyTitle: track.title,
            MPMediaItemPropertyArtist: track.artist,
            MPMediaItemPropertyPlaybackDuration: duration,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: position,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? 1.0 : 0.0,
        ]
    }
}
