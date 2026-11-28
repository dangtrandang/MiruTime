package dev.mirutime.feature.reader.api

import kotlinx.coroutines.flow.StateFlow

enum class ReaderAudioAssetType { Bgm, Sfx }

data class ReaderAudioAsset(val id: String, val title: String, val type: ReaderAudioAssetType, val localUri: String, val creator: String = "", val sourceUrl: String = "local", val license: String = "User imported", val attribution: String = "", val approved: Boolean = true)
data class ReaderAudioCue(val id: String, val chapterUrl: String, val assetId: String, val type: ReaderAudioAssetType, val blockIndex: Int, val startOffset: Int = 0, val endOffset: Int? = null, val volume: Float = 0.18f)
data class ReaderAudioUiState(val bgmEnabled: Boolean = false, val sfxEnabled: Boolean = false, val bgmVolume: Float = .18f, val sfxVolume: Float = .24f, val library: List<ReaderAudioAsset> = emptyList(), val selectedBgmId: String? = null, val cues: List<ReaderAudioCue> = emptyList())
interface ReaderAudioPort {
    val state: StateFlow<ReaderAudioUiState>
    fun setBgmEnabled(enabled: Boolean)
    fun setSfxEnabled(enabled: Boolean)
    fun setBgmVolume(volume: Float)
    fun setSfxVolume(volume: Float)
    fun importAsset(uri: String, type: ReaderAudioAssetType, title: String = "")
    fun removeAsset(id: String)
    fun selectBgm(id: String?)
    fun addCue(chapterUrl: String, assetId: String, blockIndex: Int)
    fun removeCue(id: String)
    fun previewSfx(assetId: String)
}
