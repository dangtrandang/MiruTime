package dev.mirutime.feature.reader.api

import kotlinx.coroutines.flow.StateFlow

enum class ReaderAudioAssetType { Bgm, Sfx }

data class ReaderAudioAsset(
    val id: String,
    val title: String,
    val type: ReaderAudioAssetType,
    val localUri: String,
    val creator: String = "",
    val sourceUrl: String = "local",
    val license: String = "User imported",
    val attribution: String = "",
    val approved: Boolean = true,
)

data class ReaderAudioUiState(
    val bgmEnabled: Boolean = false,
    val sfxEnabled: Boolean = false,
    val bgmVolume: Float = 0.18f,
    val sfxVolume: Float = 0.24f,
    val library: List<ReaderAudioAsset> = emptyList(),
    val selectedBgmId: String? = null,
)

interface ReaderAudioPort {
    val state: StateFlow<ReaderAudioUiState>
    fun setBgmEnabled(enabled: Boolean)
    fun setSfxEnabled(enabled: Boolean)
    fun setBgmVolume(volume: Float)
    fun setSfxVolume(volume: Float)
    fun importAsset(uri: String, type: ReaderAudioAssetType, title: String = "")
    fun removeAsset(id: String)
    fun selectBgm(id: String?)
}
