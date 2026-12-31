package local.umusic.player

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException

/**
 * The HTTP layer the engine uses to read YouTube's pages. It uses the platform's HttpURLConnection,
 * so it adds no extra libraries. Sends a browser user agent, as YouTube expects from page requests.
 */
class EngineDownloader : Downloader() {
    override fun execute(request: Request): Response {
        val url = request.url()
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = request.httpMethod()
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("User-Agent", USER_AGENT)
            request.headers().forEach { (name, values) ->
                values.forEachIndexed { index, value ->
                    if (index == 0) connection.setRequestProperty(name, value)
                    else connection.addRequestProperty(name, value)
                }
            }
            request.dataToSend()?.let { body ->
                connection.doOutput = true
                connection.outputStream.use { it.write(body) }
            }

            val code = connection.responseCode
            if (code == 429) throw ReCaptchaException("YouTube asked for a check.", url)

            val stream = if (code >= 400) connection.errorStream else connection.inputStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            val headers = connection.headerFields
                .filterKeys { it != null }
                .mapKeys { requireNotNull(it.key) }
            return Response(code, connection.responseMessage.orEmpty(), headers, text, connection.url.toString())
        } catch (e: IOException) {
            throw e
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        /** The same page user agent NewPipe sends. Audio addresses are fetched with it too, so they match. */
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0"
    }
}
