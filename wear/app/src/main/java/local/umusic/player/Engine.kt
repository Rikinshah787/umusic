package local.umusic.player

import android.net.Uri
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.ListExtractor
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.search.SearchExtractor
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/** One playable item: a YouTube video, or a file already on the watch. */
data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val audio: Uri,
    val artwork: Uri?,
)

/** One screen of results. [more] fetches the next screen, or is null at the end of the list. */
class Results(val tracks: List<Track>, val more: (suspend () -> Results)?)

/**
 * The engine. NewPipe Extractor reads YouTube's public pages to find songs and the audio of each video.
 * Nothing it returns is written to disk. Audio addresses expire, so they are looked up again when a song starts.
 */
object Engine {
    /** Marks a track as a YouTube video. The part after the colon is the video ID. */
    const val SCHEME = "youtube"

    private const val WATCH = "https://www.youtube.com/watch?v="
    private const val CACHE_MILLIS = 20 * 60 * 1000L
    private val VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")
    private val addresses = HashMap<String, Pair<String, Long>>()

    init {
        NewPipe.init(EngineDownloader())
    }

    fun isVideoId(id: String): Boolean = VIDEO_ID.matches(id)

    /** The video's own still, for songs that didn't come from a search. */
    fun cover(id: String): Uri = Uri.parse("https://i.ytimg.com/vi/$id/hqdefault.jpg")

    /** Songs matching [query], first screen. */
    suspend fun search(query: String): Results = guarded {
        val handler = ServiceList.YouTube.searchQHFactory
            .fromQuery(query, listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS), "")
        val extractor = ServiceList.YouTube.getSearchExtractor(handler)
        extractor.fetchPage()
        screen(extractor, extractor.initialPage)
    }

    /** Looks up the videos behind [ids], in the same order. Videos that can't be read are left out. */
    suspend fun tracks(ids: List<String>): List<Track> = coroutineScope {
        ids.filter { isVideoId(it) }
            .map { id -> async { try { track(id) } catch (e: IOException) { null } } }
            .awaitAll()
            .filterNotNull()
    }

    /** One song, looked up by its video ID. */
    suspend fun track(id: String): Track = guarded {
        val info = StreamInfo.getInfo(ServiceList.YouTube, WATCH + id)
        Track(
            id = id,
            title = info.name.orEmpty(),
            artist = info.uploaderName.orEmpty(),
            audio = Uri.parse("$SCHEME:$id"),
            artwork = artworkOf(info.thumbnails),
        )
    }

    /**
     * The direct address of a video's audio, looked up when the song starts. It blocks while it looks,
     * so call it off the main thread. Failures are IOExceptions, which the player reports as a playback error.
     */
    fun audioUrl(id: String): String {
        cached(id)?.let { return it }
        val url = sync {
            StreamInfo.getInfo(ServiceList.YouTube, WATCH + id).audioStreams
                .filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.isUrl }
                .maxByOrNull { it.averageBitrate }
                ?.content
                ?: throw IOException("No audio stream for this song.")
        }
        remember(id, url)
        return url
    }

    private fun screen(extractor: SearchExtractor, page: ListExtractor.InfoItemsPage<InfoItem>): Results {
        val tracks = page.items.filterIsInstance<StreamInfoItem>().mapNotNull(::trackOf)
        val more: (suspend () -> Results)? = if (!page.hasNextPage()) null else {
            val next = page.nextPage
            suspend { guarded { screen(extractor, extractor.getPage(next)) } }
        }
        return Results(tracks, more)
    }

    private fun trackOf(item: StreamInfoItem): Track? {
        val id = runCatching { ServiceList.YouTube.streamLHFactory.getId(item.url) }.getOrNull() ?: return null
        if (!isVideoId(id)) return null
        return Track(
            id = id,
            title = item.name.orEmpty(),
            artist = item.uploaderName.orEmpty(),
            audio = Uri.parse("$SCHEME:$id"),
            artwork = artworkOf(item.thumbnails),
        )
    }

    /** The largest cover that is served over https. Covers are loaded into memory only. */
    private fun artworkOf(images: List<Image>): Uri? =
        images.maxByOrNull { it.height }?.url?.takeIf { it.startsWith("https://") }?.let(Uri::parse)

    private suspend fun <T> guarded(block: () -> T): T = withContext(Dispatchers.IO) { sync(block) }

    /** Turns the extractor's own exceptions into IOExceptions, which the rest of the app already handles. */
    private inline fun <T> sync(block: () -> T): T = try {
        block()
    } catch (e: ReCaptchaException) {
        throw IOException("YouTube asked for a check. Try again later.", e)
    } catch (e: ExtractionException) {
        throw IOException(e.message ?: "Couldn't read this video.", e)
    }

    private fun cached(id: String): String? = synchronized(addresses) {
        addresses[id]?.takeIf { it.second > System.currentTimeMillis() }?.first
    }

    private fun remember(id: String, url: String) = synchronized(addresses) {
        addresses[id] = url to System.currentTimeMillis() + CACHE_MILLIS
    }
}
