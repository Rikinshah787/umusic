package local.umusic.phone

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val shared = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        shared.value = sharedText(intent)
        setContent { MaterialTheme { UmusicPhone(shared) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        shared.value = sharedText(intent)
    }

    private fun sharedText(intent: Intent?): String? =
        if (intent?.action == Intent.ACTION_SEND) intent.getStringExtra(Intent.EXTRA_TEXT) else null
}

@Composable
private fun UmusicPhone(shared: MutableState<String?>, model: PlayerModel = viewModel()) {
    var tab by remember { mutableIntStateOf(0) }
    var video by remember { mutableStateOf<YouTubeVideo?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun open(text: String) {
        val id = YouTubeLink.videoId(text)
        if (id == null) {
            message = "That isn't a YouTube video link."
            return
        }
        message = null
        model.pause()
        scope.launch { video = YouTubeLink.details(id) }
    }

    LaunchedEffect(shared.value) {
        shared.value?.let {
            shared.value = null
            tab = 0
            open(it)
        }
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Icon(Icons.Filled.PlayArrow, null) },
                    label = { Text("YouTube") },
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    icon = { Icon(Icons.AutoMirrored.Filled.List, null) },
                    label = { Text("On this phone") },
                )
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            video?.let { picked ->
                YouTubeEmbed(picked.id)
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(picked.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (picked.channel.isNotEmpty()) {
                        Text(picked.channel, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            model.title?.takeIf { video == null }?.let { title ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Button(onClick = model::toggle) { Text(if (model.isPlaying) "Pause" else "Play") }
                }
            }
            if (tab == 0) {
                LinkTab(message, onOpen = ::open)
            } else {
                LibraryTab(model, onPlay = { video = null })
            }
        }
    }
}

@Composable
private fun LinkTab(message: String?, onOpen: (String) -> Unit) {
    var text by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Text(
            "Paste a YouTube link, or share a video to umusic from the YouTube app. " +
                "It plays in YouTube's own player, with its controls and ads.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                label = { Text("YouTube link") },
                modifier = Modifier.weight(1f),
            )
            Button(
                enabled = text.isNotBlank(),
                onClick = { onOpen(text.trim()) },
                modifier = Modifier.padding(start = 8.dp),
            ) { Text("Play") }
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
    }
}

@Composable
private fun LibraryTab(model: PlayerModel, onPlay: () -> Unit) {
    val context = LocalContext.current
    val permission =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE
    var allowed by remember {
        mutableStateOf(context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED)
    }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    var songs by remember { mutableStateOf<List<Song>>(emptyList()) }

    LaunchedEffect(allowed) {
        if (allowed) songs = LocalLibrary.songs(context)
    }

    if (!allowed) {
        Column(Modifier.padding(12.dp)) {
            Text("umusic needs access to music files on this phone.")
            Button(onClick = { askPermission.launch(permission) }) { Text("Allow access") }
        }
    } else if (songs.isEmpty()) {
        Text("No music files found on this phone.", Modifier.padding(12.dp))
    } else {
        LazyColumn {
            itemsIndexed(songs) { index, song ->
                ListItem(
                    headlineContent = { Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(song.artist, maxLines = 1) },
                    modifier = Modifier.clickable {
                        onPlay()
                        model.play(songs, index)
                    },
                )
            }
        }
    }
}
