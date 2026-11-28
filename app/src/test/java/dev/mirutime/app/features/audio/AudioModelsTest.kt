package dev.mirutime.app.features.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioModelsTest {
    @Test
    fun settingsClampVolumesAndDefaultFeaturesOff() {
        val settings = ReaderAudioSettings(bgmVolume = 2f, sfxVolume = -1f).normalized()
        assertFalse(settings.bgmEnabled)
        assertFalse(settings.sfxEnabled)
        assertEquals(1f, settings.bgmVolume, 0f)
        assertEquals(0f, settings.sfxVolume, 0f)
    }

    @Test
    fun cueKeepsTextTimelineCoordinates() {
        val cue = AudioCue("rain-1", "chapter-1", "asset-1", ReaderAudioType.Sfx, 4, 12, 28)
        assertEquals(4, cue.blockIndex)
        assertEquals(12, cue.startOffset)
        assertEquals(28, cue.endOffset)
        assertTrue(cue.volume < 1f)
    }
}
