package dev.mirutime.app.features.audio

import dev.mirutime.feature.reader.api.ReaderAudioAsset
import dev.mirutime.feature.reader.api.ReaderAudioAssetType
import dev.mirutime.feature.reader.api.ReaderAudioCue

typealias ReaderAudioType = ReaderAudioAssetType
typealias AudioAsset = ReaderAudioAsset
typealias AudioCue = ReaderAudioCue

data class ReaderAudioSettings(val bgmEnabled: Boolean = false, val sfxEnabled: Boolean = false, val bgmVolume: Float = .18f, val sfxVolume: Float = .24f) {
    fun normalized() = ReaderAudioSettings(bgmEnabled, sfxEnabled, bgmVolume.coerceIn(0f, 1f), sfxVolume.coerceIn(0f, 1f))
}
