package local.umusic.player

import android.Manifest
import android.app.RemoteInput
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.itemsIndexed
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import androidx.wear.input.RemoteInputIntentHelper
import java.io.IOException
import java.net.URL
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val Amber = Color(0xFFFFB545)
private val DeepTeal = Color(0xFF08242A)
private val PanelTeal = Color(0xFF123B40)

private val UmusicColors = ColorScheme(
    primary = Amber,
    onPrimary = DeepTeal,
    surfaceContainer = PanelTeal,
    onSurface = Color.White,
    onSurfaceVariant = Color(0xFFB5CBCD),
)

class MainActivity : ComponentActivity() {
    private val player: PlayerModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme(colorScheme = UmusicColors) { UmusicApp(player) } }
    }

    override fun onStart() {
        super.onStart()
        player.visible = true
    }

    override fun onStop() {
        player.visible = false
        super.onStop()
    }
}

@Composable
private fun UmusicApp(player: PlayerModel) {
    val nav = rememberSwipeDismissableNavController()
    val openPlayer = { nav.navigate("player") { launchSingleTop = true } }
    fun open(kind: String, value: String = "") = nav.navigate("list/$kind?value=${Uri.encode(value)}")

    AppScaffold {
        SwipeDismissableNavHost(nav, startDestination = "home") {
            composable("home") {
                HomeScreen(player, ::open, openPlayer, { nav.navigate("phone") }) { nav.navigate("about") }
            }
            composable("phone") { PhoneScreen(player) }
            composable("list/{kind}?value={value}") { entry ->
                TrackListScreen(
                    player = player,
                    kind = entry.arguments?.getString("kind").orEmpty(),
                    value = entry.arguments?.getString("value").orEmpty(),
                    openPlayer = openPlayer,
                )
            }
            composable("player") { PlayerScreen(player) }
            composable("about") { AboutScreen() }
        }
    }
}

// Lists

@Composable
private fun WatchList(content: TransformingLazyColumnScope.() -> Unit) {
    val state = rememberTransformingLazyColumnState()
    ScreenScaffold(scrollState = state) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding, content = content)
    }
}

@Composable
private fun ListButton(title: String, subtitle: String? = null, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        secondaryLabel = subtitle?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        label = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    )
}

@Composable
private fun Note(text: String) =
    Text(text, Modifier.fillMaxWidth().padding(8.dp), textAlign = TextAlign.Center)

@Composable
private fun HomeScreen(
    player: PlayerModel,
    open: (kind: String, value: String) -> Unit,
    openPlayer: () -> Unit,
    openPhone: () -> Unit,
    openAbout: () -> Unit,
) {
    val search = rememberTextInput("Songs or artists") { open("search", it) }
    WatchList {
        item { ListHeader { Text("umusic", color = Amber) } }
        player.current?.let { playing ->
            item {
                Button(
                    onClick = openPlayer,
                    modifier = Modifier.fillMaxWidth(),
                    secondaryLabel = { Text(if (player.isPlaying) "Playing now" else "Paused") },
                    label = {
                        Text("${playing.mediaMetadata.title}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                )
            }
        }
        player.onPhone?.takeIf { it.playing }?.let { song ->
            item {
                ListButton(song.title, "On iPhone, play here") {
                    player.takeOver()
                    openPlayer()
                }
            }
        }
        item { ListButton("Search", "YouTube songs", onClick = search) }
        item { ListButton("Favourites") { open("favourites", "") } }
        item { ListButton("On this watch", "Plays offline") { open("files", "") } }
        item {
            if (player.phone.code == null) ListButton("Connect iPhone", onClick = openPhone)
            else ListButton("iPhone", player.phone.status.label, openPhone)
        }
        item { ListButton("About", onClick = openAbout) }
    }
}

/** Connects to umusic on the iPhone with the code it shows. */
@Composable
private fun PhoneScreen(player: PlayerModel) {
    var badCode by remember { mutableStateOf(false) }
    val enterCode = rememberTextInput("Code on iPhone") { text ->
        val code = text.filter { it in '0'..'9' }
        badCode = code.length != 8
        if (!badCode) player.connectPhone(code)
    }
    var bluetooth by remember { mutableStateOf(player.phone.canUseBluetooth) }
    val askBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        bluetooth = player.phone.canUseBluetooth
        // Without Bluetooth, Wi-Fi still works.
        if (player.phone.code == null) enterCode()
    }
    val allowBluetooth = { askBluetooth.launch(PhoneSync.bluetoothPermissions) }
    val connected = player.phone.status == PhoneSync.Status.CONNECTED
    WatchList {
        item { ListHeader { Text("iPhone") } }
        if (player.phone.code != null) item { Note(player.phone.status.label) }
        if (!connected) {
            item { Note("In umusic on the iPhone, open Yours and tap Connect a watch. Keep them close together, or on the same Wi-Fi.") }
            item { ListButton("Enter code", if (badCode) "The code has 8 digits" else null) {
                if (bluetooth || player.phone.code != null) enterCode() else allowBluetooth()
            } }
        }
        if (player.phone.code != null && !bluetooth) {
            item { ListButton("Allow Bluetooth", "Works without Wi-Fi", allowBluetooth) }
        }
        if (player.phone.code != null) item { ListButton("Disconnect") { player.disconnectPhone() } }
    }
}

/** Opens the watch's own voice and keyboard input. */
@Composable
private fun rememberTextInput(label: String, onText: (String) -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.let(RemoteInput::getResultsFromIntent)
            ?.getCharSequence("query")?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() }?.let(onText)
    }
    return {
        val input = RemoteInput.Builder("query").setLabel(label).build()
        val intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
        RemoteInputIntentHelper.putRemoteInputsExtra(intent, listOf(input))
        launcher.launch(intent)
    }
}

private sealed interface Load {
    data object Loading : Load
    data class Failed(val message: String) : Load
    data class Loaded(val tracks: List<Track>, val more: (suspend () -> Results)? = null) : Load
}

/** Outlives the visit to the player, so coming back keeps a long list and your place in it. */
private class ListModel : ViewModel() {
    var load by mutableStateOf<Load>(Load.Loading)
}

@Composable
private fun Spinner() =
    Box(Modifier.fillMaxWidth(), Alignment.Center) { CircularProgressIndicator(Modifier.size(36.dp)) }

@Composable
private fun TrackListScreen(player: PlayerModel, kind: String, value: String, openPlayer: () -> Unit) {
    val context = LocalContext.current
    val permission =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE
    var allowed by remember {
        mutableStateOf(
            kind != "files" || context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    var attempt by remember { mutableIntStateOf(0) }
    var moreFailed by remember { mutableStateOf(false) }
    val model = viewModel { ListModel() }
    val onWatch = kind == "favourites" || kind == "files"

    LaunchedEffect(kind, value, allowed, attempt) {
        if (!allowed) return@LaunchedEffect
        if (!onWatch && model.load is Load.Loaded) return@LaunchedEffect
        model.load = Load.Loading
        model.load = try {
            when (kind) {
                "favourites" -> Load.Loaded(player.library.favourites())
                "files" -> Load.Loaded(player.library.files())
                else -> Engine.search(value).let { Load.Loaded(it.tracks, it.more) }
            }
        } catch (e: IOException) {
            Load.Failed("Couldn't load music. Check the watch's connection.")
        }
    }

    WatchList {
        item {
            ListHeader {
                val title = when (kind) {
                    "search" -> value
                    "favourites" -> "Favourites"
                    else -> "On this watch"
                }
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (!allowed) {
            item { Note("umusic needs access to audio files on this watch.") }
            item { ListButton("Allow access") { askPermission.launch(permission) } }
            return@WatchList
        }
        when (val now = model.load) {
            Load.Loading -> item { Spinner() }
            is Load.Failed -> {
                item { Note(now.message) }
                item { ListButton("Try again") { attempt++ } }
            }
            is Load.Loaded -> {
                if (now.tracks.isEmpty() && now.more == null) {
                    item {
                        Note(
                            when (kind) {
                                "favourites" -> "Tap the heart while a song plays to keep it here."
                                "files" -> "No music files yet. Copy some to the watch's Music folder."
                                else -> "Nothing found."
                            },
                        )
                    }
                }
                itemsIndexed(now.tracks) { index, track ->
                    ListButton(track.title, track.artist) {
                        player.play(now.tracks, index)
                        openPlayer()
                    }
                }
                now.more?.let { loadMore ->
                    item {
                        if (moreFailed) {
                            ListButton("Try again", "Couldn't load more") { moreFailed = false }
                        } else {
                            Spinner()
                            LaunchedEffect(loadMore) {
                                try {
                                    val more = loadMore()
                                    model.load =
                                        Load.Loaded((now.tracks + more.tracks).distinctBy { it.id }, more.more)
                                } catch (e: IOException) {
                                    moreFailed = true
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// Player

@Composable
private fun PlayerScreen(player: PlayerModel) {
    val context = LocalContext.current
    val item = player.current
    val artwork = rememberArtwork(item?.mediaMetadata?.artworkUri)

    // Ask once playback starts, so the system can show its media controls.
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        val name = Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(name) != PackageManager.PERMISSION_GRANTED) {
            askNotifications.launch(name)
        }
    }

    ScreenScaffold {
        Box(Modifier.fillMaxSize().crownVolume(context), Alignment.Center) {
            artwork?.let {
                Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = 0.3f)
            }
            CircularProgressIndicator(progress = { player.progress }, modifier = Modifier.fillMaxSize().padding(3.dp))
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 26.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    "${item?.mediaMetadata?.title ?: "Nothing playing"}",
                    Modifier.basicMarquee(),
                    maxLines = 1,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    player.error ?: if (player.isBuffering) "Loading…" else "${item?.mediaMetadata?.artist ?: ""}",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { player.previous() }) { Icon(Glyphs.Previous, "Previous") }
                    FilledIconButton(onClick = player::toggle, modifier = Modifier.size(60.dp)) {
                        Icon(
                            if (player.isPlaying) Glyphs.Pause else Glyphs.Play,
                            if (player.isPlaying) "Pause" else "Play",
                        )
                    }
                    IconButton(onClick = { player.next() }, enabled = player.hasNext) { Icon(Glyphs.Next, "Next") }
                }
                Row {
                    val id = item?.mediaId
                    val favourite = id != null && id in player.library.favouriteIds
                    IconButton(onClick = { id?.let(player::toggleFavourite) }) {
                        Icon(
                            Glyphs.Heart,
                            if (favourite) "Remove favourite" else "Favourite",
                            tint = if (favourite) Amber else Color.White,
                        )
                    }
                    IconButton(onClick = { openOutputPicker(context) }) { Icon(Glyphs.Output, "Choose speaker or headphones") }
                }
            }
        }
    }
}

/** Turning the crown or bezel changes the volume. */
@Composable
private fun Modifier.crownVolume(context: Context): Modifier {
    val focus = remember { FocusRequester() }
    val audio = remember { context.getSystemService(AudioManager::class.java) }
    var turned by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    return onRotaryScrollEvent {
        turned += it.verticalScrollPixels
        if (abs(turned) > 60f) {
            val step = if (turned > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, step, AudioManager.FLAG_SHOW_UI)
            turned = 0f
        }
        true
    }.focusRequester(focus).focusable()
}

private fun openOutputPicker(context: Context) {
    val picker = Intent("com.android.settings.panel.action.MEDIA_OUTPUT")
        .putExtra("com.android.settings.panel.extra.PACKAGE_NAME", context.packageName)
    try {
        context.startActivity(picker)
    } catch (e: ActivityNotFoundException) {
        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
    }
}

/** Loads cover art into memory only. A missing cover just leaves the plain background. */
@Composable
private fun rememberArtwork(uri: Uri?): ImageBitmap? {
    val image by produceState<ImageBitmap?>(null, uri) {
        value = null
        if (uri != null) {
            value = withContext(Dispatchers.IO) {
                try {
                    URL(uri.toString()).openStream().use(BitmapFactory::decodeStream)?.asImageBitmap()
                } catch (e: IOException) {
                    null
                }
            }
        }
    }
    return image
}

@Composable
private fun AboutScreen() = WatchList {
    item { ListHeader { Text("umusic", color = Amber) } }
    item { Note("Free music with no ads and no account. Songs are found and played from YouTube by the NewPipe Extractor engine.") }
    item { Note("NewPipe Extractor is free software under the GPLv3 licence.") }
}
