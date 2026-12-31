package local.umusic.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackGuardTest {
    @Test
    fun acceptsOnDeviceMediaStoreFiles() {
        assertTrue(acceptsForNativePlayback("content://media/external/audio/media/42"))
    }

    @Test
    fun refusesYouTubeAndGoogleVideoAddresses() {
        assertFalse(acceptsForNativePlayback("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertFalse(acceptsForNativePlayback("https://rr3---sn.googlevideo.com/videoplayback?id=abc"))
        assertFalse(acceptsForNativePlayback("https://youtu.be/dQw4w9WgXcQ"))
    }

    @Test
    fun refusesOtherNetworkAddresses() {
        assertFalse(acceptsForNativePlayback("https://example.com/song.mp3"))
        assertFalse(acceptsForNativePlayback("http://example.com/song.mp3"))
    }

    @Test
    fun refusesMissingOrBrokenAddresses() {
        assertFalse(acceptsForNativePlayback("null"))
        assertFalse(acceptsForNativePlayback("not a url %%"))
    }
}
