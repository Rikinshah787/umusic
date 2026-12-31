package local.umusic.phone

import android.app.Application
import android.content.ComponentName
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch

/** Drives on-device playback through [PlaybackService]. */
class PlayerModel(app: Application) : AndroidViewModel(app) {
    var title by mutableStateOf<String?>(null)
        private set
    var isPlaying by mutableStateOf(false)
        private set

    private var controller: MediaController? = null

    init {
        viewModelScope.launch {
            val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
            val connected = MediaController.Builder(app, token).buildAsync().await()
            connected.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    title = player.currentMediaItem?.mediaMetadata?.title?.toString()
                    isPlaying = player.isPlaying
                }
            })
            controller = connected
        }
    }

    fun play(songs: List<Song>, start: Int) {
        val player = controller ?: return
        player.setMediaItems(songs.map(::toItem), start, 0)
        player.prepare()
        player.play()
    }

    fun toggle() {
        controller?.let { if (it.isPlaying) it.pause() else it.play() }
    }

    fun pause() {
        controller?.pause()
    }

    fun next() {
        controller?.seekToNextMediaItem()
    }

    override fun onCleared() {
        controller?.release()
    }

    private fun toItem(song: Song) = MediaItem.Builder()
        .setMediaId(song.id)
        .setUri(Uri.parse(song.uri))
        .setMediaMetadata(MediaMetadata.Builder().setTitle(song.title).setArtist(song.artist).build())
        .build()
}
