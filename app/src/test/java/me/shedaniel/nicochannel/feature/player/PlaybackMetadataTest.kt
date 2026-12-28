package me.shedaniel.nicochannel.feature.player

import androidx.media3.common.MediaMetadata
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackMetadataTest {
    @Test fun publishesVideoDetails() {
        val data = playbackMetadata("Episode", "Channel", "https://example.com/art.jpg", false)
        assertEquals("Episode", data.title)
        assertEquals(data.title, data.displayTitle)
        assertEquals("Channel", data.artist)
        assertEquals(data.artist, data.subtitle)
        assertEquals("https://example.com/art.jpg", data.artworkUri.toString())
        assertEquals(MediaMetadata.MEDIA_TYPE_VIDEO, data.mediaType)
    }

    @Test fun audioOnlyWithoutArtwork() {
        val data = playbackMetadata("Audio", null, "", true)
        assertNull(data.artworkUri)
        assertEquals(MediaMetadata.MEDIA_TYPE_MUSIC, data.mediaType)
    }
}
