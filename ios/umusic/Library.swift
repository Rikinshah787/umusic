import AVFoundation
import Observation

/// Favourites and the user's own audio files.
@MainActor
@Observable
final class Library {
    private(set) var files: [Track] = []
    /// Newest first. Only IDs are stored. Titles and artwork are looked up again when they're needed.
    private(set) var favouriteIDs: [String] = []
    /// Removed favourites stay here as "off", so an older copy on the watch can't bring them back.
    private var likes: [String: Like] {
        didSet {
            favouriteIDs = Self.order(likes)
            UserDefaults.standard.set(try? JSONEncoder().encode(likes), forKey: Self.likesKey)
        }
    }

    private static let likesKey = "likes"
    private static let localPrefix = "file:"
    private static let audioExtensions: Set<String> = ["mp3", "m4a", "aac", "wav", "aif", "aiff", "flac"]
    private static let folder = URL.documentsDirectory

    init() {
        let saved = UserDefaults.standard.data(forKey: Self.likesKey)
        if let saved, let decoded = try? JSONDecoder().decode([String: Like].self, from: saved) {
            likes = decoded
        } else {
            // Earlier versions kept a plain list, newest first. Only the user's own files still exist.
            let old = (UserDefaults.standard.stringArray(forKey: "favouriteTrackIDs") ?? [])
                .filter { $0.hasPrefix(Self.localPrefix) }
            let now = Date.now.milliseconds
            likes = Dictionary(uniqueKeysWithValues: old.enumerated().map { ($1, Like(on: true, at: now - Int64($0))) })
        }
        favouriteIDs = Self.order(likes)
    }

    func isFavourite(_ track: Track) -> Bool { likes[track.id]?.on == true }

    func toggleFavourite(_ track: Track) {
        likes[track.id] = Like(on: !isFavourite(track), at: Date.now.milliseconds)
    }

    /// What the watch may know about. The user's own files exist only on this iPhone.
    var sharedLikes: [String: Like] { likes.filter { !$0.key.hasPrefix(Self.localPrefix) } }

    /// Takes the watch's newer decisions.
    func merge(_ theirs: [String: Like]) {
        let newer = theirs.filter { id, like in Engine.isVideoID(id) && like.at > (likes[id]?.at ?? 0) }
        if !newer.isEmpty { likes.merge(newer) { _, new in new } }
    }

    private static func order(_ likes: [String: Like]) -> [String] {
        likes.filter(\.value.on).sorted { ($0.value.at, $0.key) > ($1.value.at, $1.key) }.map(\.key)
    }

    /// Resolves favourites to tracks, keeping their order. Local ones work offline.
    func favourites() async throws -> [Track] {
        let remoteIDs = favouriteIDs.filter { !$0.hasPrefix(Self.localPrefix) }
        let remote = try await Engine().tracks(ids: remoteIDs)
        let byID = Dictionary((remote + files).map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        return favouriteIDs.compactMap { byID[$0] }
    }

    func reloadFiles() async {
        let urls = (try? FileManager.default.contentsOfDirectory(
            at: Self.folder, includingPropertiesForKeys: nil, options: .skipsHiddenFiles)) ?? []
        var loaded: [Track] = []
        for url in urls where Self.audioExtensions.contains(url.pathExtension.lowercased()) {
            loaded.append(await Self.readTrack(at: url))
        }
        files = loaded.sorted { $0.title.localizedStandardCompare($1.title) == .orderedAscending }
    }

    /// Copies picked files into the app so they stay available offline.
    func importFiles(_ urls: [URL]) async throws {
        for source in urls {
            let scoped = source.startAccessingSecurityScopedResource()
            defer { if scoped { source.stopAccessingSecurityScopedResource() } }
            let target = Self.folder.appending(path: source.lastPathComponent)
            if !FileManager.default.fileExists(atPath: target.path) {
                try FileManager.default.copyItem(at: source, to: target)
            }
        }
        await reloadFiles()
    }

    private static func readTrack(at url: URL) async -> Track {
        let asset = AVURLAsset(url: url)
        let metadata = (try? await asset.load(.commonMetadata)) ?? []
        let duration = (try? await asset.load(.duration).seconds) ?? 0

        func text(_ identifier: AVMetadataIdentifier) async -> String? {
            let item = AVMetadataItem.metadataItems(from: metadata, filteredByIdentifier: identifier).first
            return try? await item?.load(.stringValue)
        }

        return Track(
            id: localPrefix + url.lastPathComponent,
            title: await text(.commonIdentifierTitle) ?? url.deletingPathExtension().lastPathComponent,
            artist: await text(.commonIdentifierArtist) ?? "On this iPhone",
            duration: duration.isFinite ? duration : 0,
            artworkURL: nil,
            fileURL: url
        )
    }
}
