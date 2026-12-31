package local.umusic.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YouTubeLinkTest {
    @Test
    fun readsIdFromCommonLinkForms() {
        assertEquals("dQw4w9WgXcQ", YouTubeLink.videoId("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", YouTubeLink.videoId("https://youtu.be/dQw4w9WgXcQ?si=abc"))
        assertEquals("dQw4w9WgXcQ", YouTubeLink.videoId("https://m.youtube.com/watch?feature=share&v=dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", YouTubeLink.videoId("https://music.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", YouTubeLink.videoId("https://www.youtube.com/shorts/dQw4w9WgXcQ"))
    }

    @Test
    fun findsLinkInSharedText() {
        assertEquals(
            "dQw4w9WgXcQ",
            YouTubeLink.videoId("Check this out https://youtu.be/dQw4w9WgXcQ and tell me"),
        )
    }

    @Test
    fun rejectsOtherSitesAndBadIds() {
        assertNull(YouTubeLink.videoId("https://example.com/watch?v=dQw4w9WgXcQ"))
        assertNull(YouTubeLink.videoId("https://www.youtube.com/watch?v=short"))
        assertNull(YouTubeLink.videoId("https://www.youtube.com/channel/UC123"))
        assertNull(YouTubeLink.videoId("no link here"))
    }
}
