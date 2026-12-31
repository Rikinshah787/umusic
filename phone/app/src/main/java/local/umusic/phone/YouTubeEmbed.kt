package local.umusic.phone

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

private const val PLAYER_ORIGIN = "https://umusic.local/"
private val VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")

/** YouTube's own player, shown on screen with its controls and ads. It pauses when the app stops. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YouTubeEmbed(videoId: String, modifier: Modifier = Modifier) {
    require(VIDEO_ID.matches(videoId)) { "Not a YouTube video ID." }
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val webView = remember { createWebView(context) }

    DisposableEffect(owner, webView) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                webView.evaluateJavascript("if (window.player && player.pauseVideo) player.pauseVideo();", null)
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    AndroidView(
        modifier = modifier.fillMaxWidth().height(220.dp),
        factory = { webView },
        update = { view ->
            if (view.tag != videoId) {
                view.tag = videoId
                view.loadDataWithBaseURL(PLAYER_ORIGIN, playerPage(videoId), "text/html", "utf-8", null)
            }
        },
        onRelease = { it.destroy() },
    )
}

@SuppressLint("SetJavaScriptEnabled")
private fun createWebView(context: Context): WebView = WebView(context).apply {
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.mediaPlaybackRequiresUserGesture = false
    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val host = request.url.host.orEmpty()
            return !(host == "www.youtube.com" || host == "umusic.local" || host.endsWith(".google.com"))
        }
    }
}

private fun playerPage(videoId: String) = """
    <!doctype html>
    <html>
    <head>
      <meta name="viewport" content="width=device-width, initial-scale=1">
      <style>html, body, #player { margin: 0; height: 100%; width: 100%; background: #000; }</style>
    </head>
    <body>
      <div id="player"></div>
      <script src="https://www.youtube.com/iframe_api"></script>
      <script>
        var player;
        function onYouTubeIframeAPIReady() {
          player = new YT.Player('player', {
            videoId: '$videoId',
            width: '100%',
            height: '100%',
            playerVars: { playsinline: 1, autoplay: 1, rel: 0 }
          });
        }
      </script>
    </body>
    </html>
""".trimIndent()
