package local.umusic.player

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val LOCAL_PREFIX = "file:"

/** Favourites and audio files stored on the watch. */
class Library(private val context: Context) {
    private val prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)

    /** Removed favourites stay here as "off", so an older copy on the iPhone can't bring them back. */
    private var likes by mutableStateOf(readLikes())

    /** Newest first. Only IDs are stored. Titles and artwork are looked up again when they're needed. */
    val favouriteIds by derivedStateOf {
        likes.entries.filter { it.value.on }.sortedByDescending { it.value.at }.map { it.key }
    }

    /** What the iPhone may know about. Files exist only on this watch. */
    val sharedLikes get() = likes.filterKeys { !it.startsWith(LOCAL_PREFIX) }

    fun toggleFavourite(id: String) =
        save(likes + (id to Like(on = likes[id]?.on != true, at = System.currentTimeMillis())))

    /** Takes the iPhone's newer decisions. */
    fun merge(theirs: Map<String, Like>) {
        val newer = theirs.filter { (id, like) -> Engine.isVideoId(id) && like.at > (likes[id]?.at ?: 0) }
        if (newer.isNotEmpty()) save(likes + newer)
    }

    private fun save(new: Map<String, Like>) {
        likes = new
        prefs.edit { putString("likes", likesToJson(new).toString()) }
    }

    /** Resolves favourites to tracks, keeping their order. */
    suspend fun favourites(): List<Track> {
        val (local, remote) = favouriteIds.partition { it.startsWith(LOCAL_PREFIX) }
        val tracks = Engine.tracks(remote) + if (local.isEmpty()) emptyList() else files()
        val byId = tracks.associateBy { it.id }
        return favouriteIds.mapNotNull { byId[it] }
    }

    suspend fun files(): List<Track> = withContext(Dispatchers.IO) {
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val columns = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
        )
        val found = mutableListOf<Track>()
        context.contentResolver.query(
            collection, columns, "${MediaStore.Audio.Media.IS_MUSIC} != 0", null, "${MediaStore.Audio.Media.TITLE} ASC",
        )?.use { row ->
            while (row.moveToNext()) {
                val id = row.getLong(0)
                found += Track(
                    id = LOCAL_PREFIX + id,
                    title = row.getString(1),
                    artist = row.getString(2)?.takeIf { it != MediaStore.UNKNOWN_STRING } ?: "On this watch",
                    audio = ContentUris.withAppendedId(collection, id),
                    artwork = null,
                )
            }
        }
        found
    }

    private fun readLikes(): Map<String, Like> {
        prefs.getString("likes", null)?.let { return likesFromJson(JSONObject(it)) }
        // Earlier versions kept a plain list, newest first.
        val old = JSONArray(prefs.getString("favourites", "[]"))
        val now = System.currentTimeMillis()
        return (0 until old.length()).associate { old.getString(it) to Like(on = true, at = now - it) }
            .filterKeys { it.startsWith(LOCAL_PREFIX) || Engine.isVideoId(it) }
    }
}
