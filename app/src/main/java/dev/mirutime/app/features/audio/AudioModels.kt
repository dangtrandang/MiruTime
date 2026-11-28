package dev.mirutime.app.features.audio

import dev.mirutime.feature.reader.api.ReaderAudioAsset
import dev.mirutime.feature.reader.api.ReaderAudioAssetType

typealias ReaderAudioType = ReaderAudioAssetType
typealias AudioAsset = ReaderAudioAsset

data class AudioCue(val id: String, val chapterUrl: String, val assetId: String, val type: ReaderAudioType, val blockIndex: Int, val startOffset: Int = 0, val endOffset: Int? = null, val volume: Float = 0.18f, val fadeMs: Long = 400L)

data class ReaderAudioSettings(val bgmEnabled: Boolean = false, val sfxEnabled: Boolean = false, val bgmVolume: Float = 0.18f, val sfxVolume: Float = 0.24f) {
    fun normalized() = copy(bgmVolume = bgmVolume.coerceIn(0f, 1f), sfxVolume = sfxVolume.coerceIn(0f, 1f))
}
