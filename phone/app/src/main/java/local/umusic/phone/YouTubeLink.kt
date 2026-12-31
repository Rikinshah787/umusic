package local.umusic.phone

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class YouTubeVideo(val id: String, val title: String, val channel: String)

/** Reads the video ID from a YouTube link. The title comes from YouTube's public oEmbed endpoint, which needs no key. */
object YouTubeLink {
    private val ID = Regex("^[A-Za-z0-9_-]{11}$")
    private val URL_IN_TEXT = Regex("""https?://\S+""")
    private val HOSTS = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be")

    fun videoId(text: String): String? {
        val address = URL_IN_TEXT.find(text)?.value ?: return null
        val uri = runCatching { URI(address) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (host !in HOSTS) return null
        val path = uri.path.orEmpty()
        val id = when {
            host == "youtu.be" -> path.trim('/').substringBefore('/')
            path == "/watch" -> query(uri)["v"]
            path.startsWith("/shorts/") || path.startsWith("/embed/") || path.startsWith("/live/") ->
                path.split('/').getOrNull(2)
            else -> null
        }
        return id?.takeIf { ID.matches(it) }
    }

    suspend fun details(id: String): YouTubeVideo = withContext(Dispatchers.IO) {
        val watch = "https://www.youtube.com/watch?v=$id"
        val endpoint = "https://www.youtube.com/oembed?format=json&url=" + URLEncoder.encode(watch, "UTF-8")
        val fallback = YouTubeVideo(id, "YouTube video", "")
        try {
            val connection = URL(endpoint).openConnection() as HttpURLConnection
            connection.connectTimeout = 15_000
            connection.readTimeout = 20_000
            try {
                if (connection.responseCode != 200) return@withContext fallback
                val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
                YouTubeVideo(
                    id = id,
                    title = json.optString("title").ifEmpty { fallback.title },
                    channel = json.optString("author_name"),
                )
            } finally {
                connection.disconnect()
            }
        } catch (e: IOException) {
            fallback
        }
    }

    private fun query(uri: URI): Map<String, String> =
        uri.rawQuery.orEmpty().split('&').mapNotNull { pair ->
            val parts = pair.split('=', limit = 2)
            if (parts.size == 2) parts[0] to URLDecoder.decode(parts[1], "UTF-8") else null
        }.toMap()
}
