package dev.mirutime.feature.reader.api

import kotlinx.coroutines.flow.StateFlow

data class ReaderAudioUiState(
    val bgmEnabled: Boolean = false,
    val sfxEnabled: Boolean = false,
    val bgmVolume: Float = 0.18f,
    val sfxVolume: Float = 0.24f,
)

interface ReaderAudioPort {
    val state: StateFlow<ReaderAudioUiState>
    fun setBgmEnabled(enabled: Boolean)
    fun setSfxEnabled(enabled: Boolean)
    fun setBgmVolume(volume: Float)
    fun setSfxVolume(volume: Float)
}
