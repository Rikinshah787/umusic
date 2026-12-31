@preconcurrency import AVFoundation
import YouTubeKit

/// One playable item: a YouTube video or a file the user added.
struct Track: Identifiable, Hashable, Sendable {
    let id: String
    let title: String
    let artist: String
    /// Seconds, or 0 when it isn't known until the song loads.
    let duration: Double
    let artworkURL: URL?
    /// Set for the user's own files. A YouTube song's address expires, so it is looked up when the song starts.
    let fileURL: URL?

    var isLocal: Bool { fileURL != nil }
}

/// Something AVPlayer can play, with its real length in seconds when YouTube states it.
struct Media: Sendable {
    let asset: AVAsset
    let duration: Double?
}

enum EngineError: LocalizedError {
    case badResponse(Int)
    case unreadable
    case noAudio
    case noVideo

    var errorDescription: String? {
        switch self {
        case .badResponse(let code): "YouTube returned an error (\(code)). Try again in a moment."
        case .unreadable: "YouTube's answer couldn't be read. The app may need an update."
        case .noAudio: "There is no playable audio for this song."
        case .noVideo: "There is no playable video for this song."
        }
    }
}

/// Finds songs on YouTube Music and the audio of each one. The iPhone's counterpart to the watch's Engine.kt:
/// NewPipe Extractor needs Java, so here YouTubeKit resolves the audio. Nothing is written to disk.
struct Engine: Sendable {
    static let moods = ["Top hits", "Electronic", "Hip-hop", "Lo-fi", "House", "Pop", "Rock", "Ambient", "Jazz"]

    /// Limits a YouTube Music search to songs.
    private static let songsOnly = "Eg-KAQwIARAAGAAgACgAMABqChAEEAUQAxAKEAk%3D"
    /// Limits it to videos.
    private static let videosOnly = "Eg-KAQwIABABGAAgACgAMABqChAEEAUQAxAKEAk%3D"

    private static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 20
        return URLSession(configuration: config)
    }()

    static func isVideoID(_ id: String) -> Bool {
        id.wholeMatch(of: /[A-Za-z0-9_-]{11}/) != nil
    }

    func search(_ text: String) async throws -> [Track] {
        var seen = Set<String>()
        return try await results(for: text, params: Self.songsOnly)
            .compactMap(Self.track)
            .filter { seen.insert($0.id).inserted }
    }

    private func results(for text: String, params: String) async throws -> [[String: Any]] {
        var request = URLRequest(url: URL(string: "https://music.youtube.com/youtubei/v1/search?prettyPrint=false")!)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("https://music.youtube.com", forHTTPHeaderField: "Origin")
        let client = ["clientName": "WEB_REMIX", "clientVersion": "1.20261201.01.00", "hl": "en", "gl": "US"]
        request.httpBody = try JSONSerialization.data(withJSONObject: [
            "context": ["client": client], "query": text, "params": params,
        ])
        let json = try JSONSerialization.jsonObject(with: try await load(request))
        guard let root = json as? [String: Any], root["contents"] != nil else { throw EngineError.unreadable }
        return Self.find("musicResponsiveListItemRenderer", in: root)
    }

    /// Looks up favourites, returned in the order of `ids`. Videos that no longer exist are left out.
    func tracks(ids: [String]) async throws -> [Track] {
        let found = try await withThrowingTaskGroup(of: Track?.self) { group in
            for id in ids where Self.isVideoID(id) { group.addTask { try await track(id: id) } }
            return try await group.reduce(into: [String: Track]()) { result, track in
                if let track { result[track.id] = track }
            }
        }
        return ids.compactMap { found[$0] }
    }

    /// A song's audio, in a format AVPlayer can play.
    func audio(id: String) async throws -> Media {
        // Local only: the library can also use its author's server, which this app never contacts.
        let streams = try await YouTube(videoID: id, methods: [.local]).streams
        guard let best = streams.filterAudioOnly()
            .filter({ $0.fileExtension == .m4a && $0.isNativelyPlayable })
            .highestAudioBitrateStream()
        else { throw EngineError.noAudio }
        // AVPlayer never starts very long audio-only files. The one with a small video in it starts at once.
        let isLong = (Self.statedDuration(of: best.url) ?? 0) > 600
        let withVideo = streams.filterVideoAndAudio().filter { $0.isNativelyPlayable }.lowestResolutionStream()
        let chosen = isLong ? withVideo ?? best : best
        // YouTube refuses requests that come too soon after the lookup.
        try await chosen.waitUntilAvailable()
        return Self.media(chosen.url)
    }

    /// The song's official music video, or its own video (often just the cover) when it has none.
    func video(for track: Track) async throws -> Media {
        let id = (try? await musicVideoID(for: track)) ?? track.id
        let streams = try await YouTube(videoID: id, methods: [.local]).streams
        // Only small videos come with sound. Sharper ones have to be joined with their audio.
        let small = streams.filterVideoAndAudio().filter { $0.isNativelyPlayable }.highestResolutionStream()
        let picture = streams.filterVideoOnly()
            .filter {
                guard case .avc1 = $0.videoCodec else { return false }
                return $0.fileExtension == .mp4 && ($0.videoResolution ?? 0) <= 720
            }
            .highestResolutionStream()
        let sound = streams.filterAudioOnly()
            .filter { $0.fileExtension == .m4a && $0.isNativelyPlayable }
            .highestAudioBitrateStream()
        // Long videos take too long to join.
        if let picture, let sound, let length = Self.statedDuration(of: picture.url), length <= 600,
           let joined = try? await Self.join(picture: picture, sound: sound, length: length) {
            return joined
        }
        try Task.checkCancellation()
        guard let small else { throw EngineError.noVideo }
        try await small.waitUntilAvailable()
        return Self.media(small.url)
    }

    private static func media(_ url: URL) -> Media {
        Media(asset: AVURLAsset(url: url), duration: statedDuration(of: url))
    }

    private static func join(picture: YouTubeKit.Stream, sound: YouTubeKit.Stream, length: Double) async throws -> Media {
        try await picture.waitUntilAvailable()
        try await sound.waitUntilAvailable()
        async let pictures = AVURLAsset(url: picture.url).loadTracks(withMediaType: .video)
        async let sounds = AVURLAsset(url: sound.url).loadTracks(withMediaType: .audio)
        let whole = CMTimeRange(start: .zero, duration: CMTime(seconds: length, preferredTimescale: 600))
        let joined = AVMutableComposition()
        for (source, type) in [(try await pictures.first, AVMediaType.video), (try await sounds.first, .audio)] {
            guard let source, let target = joined.addMutableTrack(
                withMediaType: type, preferredTrackID: kCMPersistentTrackID_Invalid) else { throw EngineError.noVideo }
            try target.insertTimeRange(whole, of: source, at: .zero)
        }
        return Media(asset: joined.copy() as! AVComposition, duration: length)
    }

    /// Songs on YouTube Music are separate from their videos, so the video is looked up by title and artist.
    private func musicVideoID(for track: Track) async throws -> String? {
        let title = Self.plain(track.title), artist = Self.plain(track.artist)
        guard !title.isEmpty, !artist.isEmpty else { return nil }
        let official = try await results(for: "\(track.title) \(track.artist)", params: Self.videosOnly)
            .filter { item in
                Self.find("watchEndpointMusicConfig", in: item)
                    .contains { $0["musicVideoType"] as? String == "MUSIC_VIDEO_TYPE_OMV" }
            }
            .compactMap(Self.track)
            .filter { video in
                let theirs = Self.plain(video.artist)
                return !theirs.isEmpty && (artist.contains(theirs) || theirs.contains(artist))
            }
        // Remixes and live versions have longer titles, so an exact one comes first.
        return (official.first { Self.plain($0.title) == title }
            ?? official.first { Self.plain($0.title).contains(title) })?.id
    }

    /// Lowercase, without accents, punctuation or anything in brackets, for comparing titles.
    private static func plain(_ text: String) -> String {
        text.replacing(/[(\[].*?[)\]]/, with: "")
            .folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil)
            .filter { $0.isLetter || $0.isNumber }
    }

    /// The length YouTube writes into an audio address, in seconds.
    static func statedDuration(of url: URL) -> Double? {
        URLComponents(url: url, resolvingAgainstBaseURL: false)?
            .queryItems?.first { $0.name == "dur" }?.value.flatMap(Double.init)
    }

    /// Title and channel from YouTube's public oEmbed endpoint, or nil if the video is gone or private.
    private func track(id: String) async throws -> Track? {
        struct Details: Decodable { let title: String; let author_name: String }
        let url = URL(string: "https://www.youtube.com/oembed")!.appending(queryItems: [
            URLQueryItem(name: "format", value: "json"),
            URLQueryItem(name: "url", value: "https://www.youtube.com/watch?v=\(id)"),
        ])
        let data: Data
        do {
            data = try await load(URLRequest(url: url))
        } catch EngineError.badResponse(let code) where [400, 401, 403, 404].contains(code) {
            return nil
        }
        let details = try JSONDecoder().decode(Details.self, from: data)
        return Track(
            id: id,
            title: details.title,
            artist: details.author_name.replacingOccurrences(of: " - Topic", with: ""),
            duration: 0,
            artworkURL: Self.cover(id: id),
            fileURL: nil
        )
    }

    /// The video's own still, for songs that didn't come from a search.
    static func cover(id: String) -> URL? { URL(string: "https://i.ytimg.com/vi/\(id)/hqdefault.jpg") }

    private func load(_ request: URLRequest) async throws -> Data {
        let (data, response) = try await Self.session.data(for: request)
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard status == 200 else { throw EngineError.badResponse(status) }
        return data
    }

    // MARK: Reading YouTube Music's answer

    /// Every object stored under `key`, at any depth. The page layout around the songs changes often.
    private static func find(_ key: String, in value: Any) -> [[String: Any]] {
        if let list = value as? [Any] { return list.flatMap { find(key, in: $0) } }
        guard let object = value as? [String: Any] else { return [] }
        if let match = object[key] as? [String: Any] { return [match] }
        return object.values.flatMap { find(key, in: $0) }
    }

    private static func track(_ item: [String: Any]) -> Track? {
        guard let id = (item["playlistItemData"] as? [String: Any])?["videoId"] as? String, isVideoID(id) else {
            return nil
        }
        // The first column is the title. The second is "Artist • Album • 3:45".
        let columns = find("musicResponsiveListItemFlexColumnRenderer", in: item["flexColumns"] ?? []).map { column in
            ((column["text"] as? [String: Any])?["runs"] as? [[String: Any]] ?? []).compactMap { $0["text"] as? String }
        }
        guard let title = columns.first?.joined(), !title.isEmpty else { return nil }
        let details = columns.dropFirst().first ?? []
        let covers = find("musicThumbnailRenderer", in: item["thumbnail"] ?? [:]).first?["thumbnail"] as? [String: Any]
        let cover = (covers?["thumbnails"] as? [[String: Any]])?.last?["url"] as? String
        return Track(
            id: id,
            title: title,
            artist: details.prefix { $0 != " • " }.joined(),
            duration: details.last.map(seconds) ?? 0,
            // Covers come in any size named in the address. The list only offers small ones.
            artworkURL: cover.flatMap { URL(string: $0.replacing(/=w\d+-h\d+/, with: "=w544-h544")) },
            fileURL: nil
        )
    }

    /// Reads "3:45" or "1:02:03". Anything else is 0.
    private static func seconds(_ clock: String) -> Double {
        let parts = clock.split(separator: ":").map { Double($0) }
        guard parts.count > 1, !parts.contains(nil) else { return 0 }
        return parts.compactMap { $0 }.reduce(0) { $0 * 60 + $1 }
    }
}
