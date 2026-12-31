package local.umusic.phone

import android.content.Context
import android.content.ContentUris
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class Song(val id: String, val title: String, val artist: String, val uri: String)

/** Music files already on this phone, read from MediaStore. Nothing is copied or uploaded. */
object LocalLibrary {
    suspend fun songs(context: Context): List<Song> = withContext(Dispatchers.IO) {
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val columns = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST)
        context.contentResolver.query(
            collection, columns, "${MediaStore.Audio.Media.IS_MUSIC} != 0", null,
            "${MediaStore.Audio.Media.TITLE} ASC",
        )?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    add(
                        Song(
                            id = id.toString(),
                            title = cursor.getString(1) ?: "Unknown title",
                            artist = cursor.getString(2)?.takeIf { it != MediaStore.UNKNOWN_STRING } ?: "Unknown artist",
                            uri = ContentUris.withAppendedId(collection, id).toString(),
                        ),
                    )
                }
            }
        }.orEmpty()
    }
}
