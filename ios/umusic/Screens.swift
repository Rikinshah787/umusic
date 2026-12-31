import AVKit
import SwiftUI
import UniformTypeIdentifiers

@main
struct UmusicApp: App {
    @State private var player: Player
    @State private var library: Library
    @State private var sync: WatchSync
    @Environment(\.scenePhase) private var phase

    init() {
        let player = Player()
        let library = Library()
        _player = State(initialValue: player)
        _library = State(initialValue: library)
        _sync = State(initialValue: WatchSync(library: library, player: player))
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(player)
                .environment(library)
                .environment(sync)
                .tint(.amber)
                .preferredColorScheme(.dark)
                .task { await library.reloadFiles() }
                .onChange(of: phase, initial: true) { if phase == .active { sync.start() } }
        }
    }
}

// MARK: - Look

extension Color {
    static let deepTeal = Color(red: 0.03, green: 0.14, blue: 0.16)
    static let panelTeal = Color(red: 0.07, green: 0.23, blue: 0.25)
    static let amber = Color(red: 1.0, green: 0.71, blue: 0.27)
}

/// The umusic mark: a "u" drawn as five waveform bars.
struct WaveMark: View {
    var body: some View {
        GeometryReader { proxy in
            let bar = proxy.size.width / 9
            HStack(alignment: .bottom, spacing: bar) {
                ForEach([1.0, 0.45, 0.28, 0.45, 1.0].indices, id: \.self) { i in
                    Capsule().frame(width: bar, height: proxy.size.height * [1.0, 0.45, 0.28, 0.45, 1.0][i])
                }
            }
            .frame(maxHeight: .infinity, alignment: .bottom)
        }
        .foregroundStyle(Color.amber)
        .accessibilityHidden(true)
    }
}

struct Artwork: View {
    let track: Track
    var body: some View {
        ZStack {
            Color.panelTeal
            WaveMark().frame(width: 26, height: 20).opacity(0.6)
            if let url = track.artworkURL {
                AsyncImage(url: url) { $0.resizable().scaledToFill() } placeholder: { Color.clear }
            }
        }
        .accessibilityHidden(true)
    }
}

// MARK: - Shell

struct RootView: View {
    @Environment(Player.self) private var player
    @State private var showPlayer = false

    var body: some View {
        TabView {
            Tab("Discover", systemImage: "sparkles") { DiscoverView().playerDock(open: $showPlayer) }
            Tab("Search", systemImage: "magnifyingglass") { SearchView().playerDock(open: $showPlayer) }
            Tab("Yours", systemImage: "heart") { YoursView().playerDock(open: $showPlayer) }
        }
        .sheet(isPresented: $showPlayer) { NowPlayingView() }
    }
}

private extension View {
    func playerDock(open: Binding<Bool>) -> some View {
        safeAreaInset(edge: .bottom) {
            VStack(spacing: 6) {
                WatchNowRow()
                PlayerDock { open.wrappedValue = true }
            }
        }
    }
}

/// Offers to continue the song the watch is playing.
struct WatchNowRow: View {
    @Environment(WatchSync.self) private var sync

    var body: some View {
        TimelineView(.periodic(from: .now, by: 5)) { timeline in
            if let song = sync.watchNow, song.playing, sync.isConnected(at: timeline.date) {
                HStack(spacing: 12) {
                    Image(systemName: "applewatch").foregroundStyle(Color.amber)
                    VStack(alignment: .leading) {
                        Text("Playing on your watch").font(.caption).foregroundStyle(.secondary)
                        Text(song.title).font(.subheadline).lineLimit(1)
                    }
                    Spacer(minLength: 0)
                    Button("Play here") { sync.takeOver() }.buttonStyle(.bordered).buttonBorderShape(.capsule)
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
                .background(Color.panelTeal, in: Capsule())
                .padding(.horizontal)
            }
        }
    }
}

struct PlayerDock: View {
    @Environment(Player.self) private var player
    let open: () -> Void

    var body: some View {
        if let track = player.current {
            HStack(spacing: 12) {
                Button(action: open) {
                    HStack(spacing: 12) {
                        Artwork(track: track).frame(width: 44, height: 44).clipShape(Circle())
                        VStack(alignment: .leading) {
                            Text(track.title).font(.subheadline.bold()).lineLimit(1)
                            Text(player.errorMessage ?? (player.isLoading ? "Loading…" : track.artist))
                                .font(.caption).lineLimit(1)
                                .foregroundStyle(.secondary)
                        }
                        Spacer(minLength: 0)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityHint("Opens the player")
                PlayButton(size: 44)
            }
            .padding(8)
            .background(Color.panelTeal, in: Capsule())
            .padding(.horizontal)
            .padding(.bottom, 6)
        }
    }
}

struct PlayButton: View {
    @Environment(Player.self) private var player
    let size: CGFloat

    var body: some View {
        Button { player.toggle() } label: {
            Image(systemName: player.isPlaying ? "pause.fill" : "play.fill")
                .font(.system(size: size * 0.4))
                .frame(width: size, height: size)
                .background(Color.amber, in: Circle())
                .foregroundStyle(Color.deepTeal)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(player.isPlaying ? "Pause" : "Play")
    }
}

// MARK: - Lists

struct TrackRow: View {
    @Environment(Player.self) private var player
    @Environment(Library.self) private var library
    let track: Track
    let play: () -> Void

    var body: some View {
        HStack(spacing: 12) {
            Button(action: play) {
                HStack(spacing: 12) {
                    Artwork(track: track).frame(width: 52, height: 52).clipShape(.rect(cornerRadius: 16))
                    VStack(alignment: .leading, spacing: 2) {
                        Text(track.title).lineLimit(1)
                            .foregroundStyle(player.current?.id == track.id ? Color.amber : .primary)
                        Text(track.artist).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                    }
                    Spacer(minLength: 0)
                    if track.duration > 0 {
                        Text(track.duration.clock).font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                    }
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            Menu {
                Button("Add to queue", systemImage: "text.append") { player.addToQueue(track) }
                Button(library.isFavourite(track) ? "Remove favourite" : "Favourite",
                       systemImage: library.isFavourite(track) ? "heart.slash" : "heart") {
                    library.toggleFavourite(track)
                }
            } label: {
                Image(systemName: "ellipsis").frame(width: 32, height: 44)
            }
            .accessibilityLabel("More for \(track.title)")
        }
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
    }
}

struct TrackList: View {
    @Environment(Player.self) private var player
    let tracks: [Track]

    var body: some View {
        ForEach(Array(tracks.enumerated()), id: \.element.id) { index, track in
            TrackRow(track: track) { player.play(tracks, startingAt: index) }
        }
    }
}

/// Loading, failed or loaded, so every screen reports problems the same way.
enum Load {
    case loading, failed(String), loaded([Track])

    static func run(_ work: () async throws -> [Track]) async -> Load? {
        do {
            return .loaded(try await work())
        } catch {
            // A cancelled request was replaced by a newer one, so there is nothing to show.
            return Task.isCancelled ? nil : .failed(error.localizedDescription)
        }
    }
}

struct LoadView: View {
    let state: Load
    let empty: String
    let retry: () -> Void

    var body: some View {
        switch state {
        case .loading:
            ProgressView().frame(maxWidth: .infinity).listRowBackground(Color.clear)
        case .failed(let message):
            VStack(alignment: .leading, spacing: 8) {
                Text(message)
                Button("Try again", action: retry)
            }
            .listRowBackground(Color.clear)
        case .loaded(let tracks) where tracks.isEmpty:
            Text(empty).foregroundStyle(.secondary).listRowBackground(Color.clear)
        case .loaded(let tracks):
            TrackList(tracks: tracks)
        }
    }
}

private extension View {
    func umusicList() -> some View {
        listStyle(.plain).scrollContentBackground(.hidden).background(Color.deepTeal)
    }
}

// MARK: - Screens

struct DiscoverView: View {
    @State private var mood = Engine.moods[0]
    @State private var attempt = 0
    @State private var state = Load.loading
    @State private var showAbout = false

    var body: some View {
        NavigationStack {
            List {
                ScrollView(.horizontal) {
                    HStack {
                        ForEach(Engine.moods, id: \.self) { name in
                            Button(name) { mood = name }
                                .buttonStyle(.bordered)
                                .buttonBorderShape(.capsule)
                                .tint(mood == name ? .amber : .gray)
                                .accessibilityAddTraits(mood == name ? .isSelected : [])
                        }
                    }
                }
                .scrollIndicators(.hidden)
                .listRowBackground(Color.clear)
                .listRowSeparator(.hidden)
                LoadView(state: state, empty: "Nothing found for \(mood) right now.") { attempt += 1 }
            }
            .umusicList()
            .navigationTitle("umusic")
            .toolbar {
                Button("About", systemImage: "info.circle") { showAbout = true }
            }
            .sheet(isPresented: $showAbout) { AboutView() }
            .task(id: "\(mood)#\(attempt)") {
                state = .loading
                if let result = await Load.run({ try await Engine().search(mood) }) { state = result }
            }
        }
    }
}

struct SearchView: View {
    @State private var text = ""
    @State private var attempt = 0
    @State private var state: Load?

    var body: some View {
        NavigationStack {
            List {
                if let state {
                    LoadView(state: state, empty: "No matches. Try an artist, mood or genre.") { attempt += 1 }
                } else {
                    Text("Find songs, artists, moods and genres.")
                        .foregroundStyle(.secondary).listRowBackground(Color.clear)
                }
            }
            .umusicList()
            .navigationTitle("Search")
            // Always shown: with automatic placement, iOS 27 leaves the search field out.
            .searchable(text: $text, placement: .navigationBarDrawer(displayMode: .always), prompt: "Songs or artists")
            .task(id: "\(text)#\(attempt)") {
                let query = text.trimmingCharacters(in: .whitespaces)
                guard !query.isEmpty else { state = nil; return }
                // Wait for a pause in typing before asking the server.
                try? await Task.sleep(for: .milliseconds(350))
                guard !Task.isCancelled else { return }
                state = .loading
                if let result = await Load.run({ try await Engine().search(query) }) { state = result }
            }
        }
    }
}

struct YoursView: View {
    @Environment(Library.self) private var library
    @State private var favourites = Load.loading
    @State private var attempt = 0
    @State private var picking = false
    @State private var importError: String?

    var body: some View {
        NavigationStack {
            List {
                Section("Favourites") {
                    LoadView(state: favourites, empty: "Tap ••• on a song to keep it here.") { attempt += 1 }
                }
                Section("On this iPhone") {
                    if library.files.isEmpty {
                        Text("Add your own audio files to play them offline.")
                            .foregroundStyle(.secondary).listRowBackground(Color.clear)
                    }
                    TrackList(tracks: library.files)
                    if let importError {
                        Text(importError).foregroundStyle(.red).listRowBackground(Color.clear)
                    }
                }
                Section("Your watch") { WatchSection() }
            }
            .umusicList()
            .navigationTitle("Yours")
            .toolbar { Button("Add files", systemImage: "plus") { picking = true } }
            .fileImporter(isPresented: $picking, allowedContentTypes: [.audio], allowsMultipleSelection: true) { result in
                Task {
                    do {
                        importError = nil
                        try await library.importFiles(result.get())
                    } catch {
                        importError = "Couldn't add that file: \(error.localizedDescription)"
                    }
                }
            }
            .task(id: "\(library.favouriteIDs)\(library.files.count)#\(attempt)") {
                if let result = await Load.run({ try await library.favourites() }) {
                    favourites = result
                }
            }
        }
    }
}

/// Turns syncing on and shows the code to type on the watch.
struct WatchSection: View {
    @Environment(WatchSync.self) private var sync

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            if let code = sync.code {
                TimelineView(.periodic(from: .now, by: 5)) { timeline in
                    let connected = sync.isConnected(at: timeline.date)
                    VStack(alignment: .leading, spacing: 10) {
                        Label(connected ? "Connected" : "Waiting for your watch",
                              systemImage: connected ? "checkmark.circle.fill" : "applewatch.radiowaves.left.and.right")
                            .foregroundStyle(connected ? Color.amber : .primary)
                        if let problem = sync.problem {
                            Text(problem).font(.footnote).foregroundStyle(.red)
                        } else if !connected {
                            Text("On the watch, open umusic, tap Connect iPhone, and enter this code. Keep them close together, or on the same Wi-Fi.")
                                .font(.footnote).foregroundStyle(.secondary)
                            Text("\(code.prefix(4)) \(code.suffix(4))")
                                .font(.title.monospacedDigit().bold())
                                .accessibilityLabel(code.map(String.init).joined(separator: " "))
                        }
                    }
                }
                Button("Stop syncing", role: .destructive) { sync.turnOff() }.buttonStyle(.borderless)
            } else {
                Text("Keep favourites in sync, and move a song between your watch and this iPhone.")
                    .foregroundStyle(.secondary)
                Button("Connect a watch") { sync.turnOn() }.buttonStyle(.borderless)
            }
        }
        .listRowBackground(Color.clear)
    }
}

struct NowPlayingView: View {
    @Environment(Player.self) private var player
    @Environment(Library.self) private var library
    @State private var scrub: Double?

    var body: some View {
        ScrollView {
            if let track = player.current {
                VStack(spacing: 24) {
                    if !track.isLocal {
                        Picker("Play as", selection: Binding(get: { player.showsVideo }, set: { player.setVideo($0) })) {
                            Text("Song").tag(false)
                            Text("Video").tag(true)
                        }
                        .pickerStyle(.segmented)
                        .frame(maxWidth: 220)
                        .padding(.top, 12)
                    }
                    if player.showsVideo, !track.isLocal {
                        VideoView(player: player.player)
                            .aspectRatio(16 / 9, contentMode: .fit)
                            .overlay { if player.isLoading { ProgressView().controlSize(.large) } }
                            .clipShape(.rect(cornerRadius: 16))
                    } else {
                        disc(track)
                    }
                    VStack(spacing: 4) {
                        Text(track.title).font(.title2.bold()).multilineTextAlignment(.center)
                        Text(track.artist).foregroundStyle(.secondary)
                        if let error = player.errorMessage {
                            Text(error).font(.footnote).foregroundStyle(.red)
                        }
                    }
                    scrubber
                    HStack(spacing: 36) {
                        Button("Previous", systemImage: "backward.end.fill") { player.previous() }
                        PlayButton(size: 76)
                        Button("Next", systemImage: "forward.end.fill") { player.next() }.disabled(!player.hasNext)
                    }
                    .font(.title)
                    .labelStyle(.iconOnly)
                    Button(library.isFavourite(track) ? "Favourited" : "Favourite",
                           systemImage: library.isFavourite(track) ? "heart.fill" : "heart") {
                        library.toggleFavourite(track)
                    }
                    upNext
                }
                .padding(24)
            }
        }
        .background(Color.deepTeal)
        .presentationDragIndicator(.visible)
    }

    private func disc(_ track: Track) -> some View {
        let progress = player.duration > 0 ? min(player.position / player.duration, 1) : 0
        return Artwork(track: track)
            .frame(width: 250, height: 250)
            .clipShape(Circle())
            .padding(14)
            .overlay {
                Circle().stroke(Color.panelTeal, lineWidth: 6)
                Circle().trim(from: 0, to: progress)
                    .stroke(Color.amber, style: StrokeStyle(lineWidth: 6, lineCap: .round))
                    .rotationEffect(.degrees(-90))
            }
            .padding(.top, 20)
    }

    private var scrubber: some View {
        VStack {
            Slider(
                value: Binding(get: { scrub ?? min(player.position, player.duration) }, set: { scrub = $0 }),
                in: 0...max(player.duration, 1)
            ) { editing in
                if !editing, let target = scrub {
                    player.seek(to: target)
                    scrub = nil
                }
            }
            .accessibilityLabel("Position")
            HStack {
                Text((scrub ?? player.position).clock)
                Spacer()
                Text(player.duration.clock)
            }
            .font(.caption.monospacedDigit())
            .foregroundStyle(.secondary)
        }
    }

    @ViewBuilder private var upNext: some View {
        if player.hasNext {
            VStack(alignment: .leading, spacing: 10) {
                Text("Up next").font(.headline)
                ForEach(Array(player.queue.enumerated().dropFirst(player.index + 1).prefix(10)), id: \.offset) { offset, track in
                    Button { player.play(player.queue, startingAt: offset) } label: {
                        HStack {
                            Text(track.title).lineLimit(1)
                            Spacer()
                            Text(track.artist).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                        }
                    }
                    .buttonStyle(.plain)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

/// The system video player, for its full screen, AirPlay and picture in picture.
struct VideoView: UIViewControllerRepresentable {
    let player: AVPlayer

    func makeUIViewController(context: Context) -> AVPlayerViewController {
        let controller = AVPlayerViewController()
        controller.player = player
        // Player sets the lock screen details itself.
        controller.updatesNowPlayingInfoCenter = false
        controller.canStartPictureInPictureAutomaticallyFromInline = true
        return controller
    }

    func updateUIViewController(_ controller: AVPlayerViewController, context: Context) {}
}

struct AboutView: View {
    var body: some View {
        VStack(spacing: 18) {
            WaveMark().frame(width: 90, height: 70)
            Text("umusic").font(.largeTitle.bold())
            Text("Free music with no ads and no account. Songs are found and played from YouTube.")
                .multilineTextAlignment(.center)
            Text("umusic is free software under the GPLv3 licence. It is not connected to YouTube or Google.")
                .font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center)
            Link("YouTube terms", destination: URL(string: "https://www.youtube.com/t/terms")!)
            Link("Google privacy policy", destination: URL(string: "https://policies.google.com/privacy")!)
        }
        .padding(32)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color.deepTeal)
    }
}

extension Double {
    /// Formats seconds as m:ss, or h:mm:ss for long mixes.
    var clock: String {
        let total = isFinite ? max(Int(self), 0) : 0
        let (h, m, s) = (total / 3600, total / 60 % 60, total % 60)
        return h > 0 ? String(format: "%d:%02d:%02d", h, m, s) : String(format: "%d:%02d", m, s)
    }
}
