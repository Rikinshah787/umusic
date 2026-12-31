package local.umusic.player

import android.app.Application
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Keeps music playing when the app is closed, and provides the system media controls. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val music = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        // A YouTube track's audio address is looked up here, when the song starts. The queue never holds it.
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(EngineDownloader.USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
        // DefaultDataSource also reads the user's own files, which have content:// addresses.
        val resolving = ResolvingDataSource.Factory(DefaultDataSource.Factory(this, http)) { spec ->
            if (spec.uri.scheme == Engine.SCHEME) {
                spec.buildUpon().setUri(Uri.parse(Engine.audioUrl(spec.uri.schemeSpecificPart))).build()
            } else {
                spec
            }
        }
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(resolving))
            .setAudioAttributes(music, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .setCallback(ResolveItems)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (session?.player?.isPlaying != true) stopSelf()
    }

    override fun onDestroy() {
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    /** Playback addresses arrive as request metadata. Only YouTube videos and on-watch files are accepted. */
    private object ResolveItems : MediaSession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> = Futures.immediateFuture(
            mediaItems.mapNotNull { item ->
                item.requestMetadata.mediaUri
                    ?.takeIf { (it.scheme == Engine.SCHEME && Engine.isVideoId(it.schemeSpecificPart)) || it.scheme == "content" }
                    ?.let { item.buildUpon().setUri(it).build() }
            },
        )
    }
}

/** Screen state for the player, mirrored from the playback service. */
class PlayerModel(app: Application) : AndroidViewModel(app) {
    val library = Library(app)
    val phone = PhoneSync(app)

    /** The song on the iPhone, as of the last time it answered. */
    var onPhone by mutableStateOf<NowPlaying?>(null)
        private set

    /** Whether the app is on screen. The iPhone is only called while it is, or while music plays. */
    var visible = false
        set(value) {
            field = value
            if (value) callPhone.trySend(Unit)
        }

    private val callPhone = Channel<Unit>(Channel.CONFLATED)
    private var startedAt = 0L
    private var tookOver = 0L
    private var handledTakeover = System.currentTimeMillis()

    var current by mutableStateOf<MediaItem?>(null)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var isBuffering by mutableStateOf(false)
        private set
    var hasNext by mutableStateOf(false)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    private var controller: MediaController? = null

    init {
        viewModelScope.launch {
            val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
            val connected = MediaController.Builder(app, token).buildAsync().await()
            controller = connected
            connected.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = sync(player)
            })
            sync(connected)
            while (isActive) {
                val length = connected.duration
                progress = if (length > 0) connected.currentPosition.toFloat() / length else 0f
                delay(500)
            }
        }
        viewModelScope.launch {
            while (isActive) {
                if (visible || isPlaying) talkToPhone()
                withTimeoutOrNull(5_000) { callPhone.receive() }
            }
        }
    }

    fun connectPhone(code: String) {
        phone.connect(code)
        callPhone.trySend(Unit)
    }

    fun disconnectPhone() {
        phone.disconnect()
        onPhone = null
    }

    fun toggleFavourite(id: String) {
        library.toggleFavourite(id)
        callPhone.trySend(Unit)
    }

    /** Continues the iPhone's song here. The iPhone pauses as soon as it hears about it. */
    fun takeOver() {
        val song = onPhone ?: return
        val track = Track(
            song.id, song.title, song.artist, Uri.parse("${Engine.SCHEME}:${song.id}"), Engine.cover(song.id),
        )
        play(listOf(track), 0, (song.position * 1000).toLong())
        tookOver = System.currentTimeMillis()
        onPhone = null
        callPhone.trySend(Unit)
    }

    private suspend fun talkToPhone() {
        val item = controller?.currentMediaItem?.takeIf { Engine.isVideoId(it.mediaId) }
        val now = item?.let {
            NowPlaying(
                id = it.mediaId,
                title = "${it.mediaMetadata.title ?: ""}",
                artist = "${it.mediaMetadata.artist ?: ""}",
                position = (controller?.currentPosition ?: 0) / 1000.0,
                playing = isPlaying,
            )
        }
        val theirs = phone.exchange(SyncState(library.sharedLikes, now, tookOver))
        onPhone = theirs?.now?.takeIf { Engine.isVideoId(it.id) }
        if (theirs == null) return
        library.merge(theirs.likes)
        if (theirs.tookOver > handledTakeover) {
            handledTakeover = theirs.tookOver
            if (theirs.tookOver > startedAt) controller?.pause()
        }
    }

    fun play(tracks: List<Track>, start: Int, positionMs: Long = 0) {
        val player = controller ?: return
        startedAt = System.currentTimeMillis()
        player.setMediaItems(tracks.map(::toItem), start, positionMs)
        player.prepare()
        player.play()
    }

    fun toggle() {
        val player = controller ?: return
        if (player.isPlaying) {
            player.pause()
        } else {
            startedAt = System.currentTimeMillis()
            // After a failure or the end of the queue, the player needs preparing again.
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
            player.play()
        }
    }

    fun next() = controller?.seekToNextMediaItem()

    fun previous() = controller?.seekToPrevious()

    override fun onCleared() {
        controller?.release()
    }

    private fun sync(player: Player) {
        current = player.currentMediaItem
        isPlaying = player.isPlaying
        isBuffering = player.playbackState == Player.STATE_BUFFERING
        hasNext = player.hasNextMediaItem()
        error = player.playerError?.let(::explain)
    }

    private fun explain(failure: PlaybackException) = when (failure.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "No connection"
        else -> "Can't play this song"
    }

    private fun toItem(track: Track) = MediaItem.Builder()
        .setMediaId(track.id)
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(track.audio).build())
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artist)
                .setArtworkUri(track.artwork)
                .build(),
        )
        .build()
}
