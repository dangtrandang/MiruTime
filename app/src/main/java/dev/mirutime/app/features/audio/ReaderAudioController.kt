package dev.mirutime.app.features.audio

import android.content.Context
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import dev.mirutime.feature.reader.api.ReaderAudioAsset
import dev.mirutime.feature.reader.api.ReaderAudioAssetType
import dev.mirutime.feature.reader.api.ReaderAudioCue
import dev.mirutime.feature.reader.api.ReaderAudioPort
import dev.mirutime.feature.reader.api.ReaderAudioUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class ReaderAudioController(context: Context) : ReaderAudioPort, AutoCloseable {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("reader_audio", Context.MODE_PRIVATE)
    private val attrs = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
    private val bgmPlayer = ExoPlayer.Builder(appContext).build().apply { setAudioAttributes(attrs, true); repeatMode = ExoPlayer.REPEAT_MODE_ALL }
    private val sfxPlayer = ExoPlayer.Builder(appContext).build().apply { setAudioAttributes(attrs, true) }
    private var narratorPlaying = false
    private var currentBgmUri: Uri? = null
    private var settings = ReaderAudioSettings(prefs.getBoolean("bgm_enabled", false), prefs.getBoolean("sfx_enabled", false), prefs.getFloat("bgm_volume", .18f), prefs.getFloat("sfx_volume", .24f)).normalized()
    private var assets = loadAssets()
    private var selectedBgmId: String? = prefs.getString("selected_bgm", null)
    private var cues = emptyList<dev.mirutime.feature.reader.api.ReaderAudioCue>()
    private val _state = MutableStateFlow(ReaderAudioUiState(settings.bgmEnabled, settings.sfxEnabled, settings.bgmVolume, settings.sfxVolume, assets, selectedBgmId, cues))
    override val state: StateFlow<ReaderAudioUiState> = _state.asStateFlow()
    init { applySettings(); selectedBgmId?.let { id -> assets.firstOrNull { it.id == id }?.let(::setBgm) } }
    private fun emit() { _state.value = ReaderAudioUiState(settings.bgmEnabled, settings.sfxEnabled, settings.bgmVolume, settings.sfxVolume, assets, selectedBgmId, cues) }
    override fun addCue(chapterUrl: String, assetId: String, blockIndex: Int) { if (assets.any { it.id == assetId && it.type == ReaderAudioAssetType.Sfx }) { cues = cues + ReaderAudioCue(UUID.randomUUID().toString(), chapterUrl, assetId, ReaderAudioAssetType.Sfx, blockIndex); emit() } }
    override fun removeCue(id: String) { cues = cues.filterNot { it.id == id }; emit() }
    override fun previewSfx(assetId: String) { playSfx(assets.firstOrNull { it.id == assetId }) }
    private fun applySettings() { bgmPlayer.volume = if (settings.bgmEnabled) settings.bgmVolume else 0f; sfxPlayer.volume = if (settings.sfxEnabled) settings.sfxVolume else 0f; emit() }
    private fun saveSettings() { prefs.edit().putBoolean("bgm_enabled", settings.bgmEnabled).putBoolean("sfx_enabled", settings.sfxEnabled).putFloat("bgm_volume", settings.bgmVolume).putFloat("sfx_volume", settings.sfxVolume).apply() }
    override fun setBgmEnabled(enabled: Boolean) { settings = settings.copy(bgmEnabled = enabled); saveSettings(); applySettings(); if (!enabled) bgmPlayer.pause() else if (narratorPlaying) bgmPlayer.play() }
    override fun setSfxEnabled(enabled: Boolean) { settings = settings.copy(sfxEnabled = enabled); saveSettings(); applySettings() }
    override fun setBgmVolume(volume: Float) { settings = settings.copy(bgmVolume = volume).normalized(); saveSettings(); applySettings() }
    override fun setSfxVolume(volume: Float) { settings = settings.copy(sfxVolume = volume).normalized(); saveSettings(); applySettings() }
    override fun importAsset(uri: String, type: ReaderAudioAssetType, title: String) { val asset = ReaderAudioAsset(UUID.randomUUID().toString(), title.ifBlank { uri.substringAfterLast('/').substringBeforeLast('.') }, type, uri); assets = (assets + asset); saveAssets(); if (type == ReaderAudioAssetType.Bgm && selectedBgmId == null) selectBgm(asset.id); emit() }
    override fun removeAsset(id: String) { assets = assets.filterNot { it.id == id }; if (selectedBgmId == id) selectBgm(null); saveAssets(); emit() }
    override fun selectBgm(id: String?) { selectedBgmId = id; prefs.edit().putString("selected_bgm", id).apply(); setBgm(assets.firstOrNull { it.id == id }); emit() }
    private fun setBgm(asset: ReaderAudioAsset?) { val uri = asset?.localUri?.takeIf(String::isNotBlank)?.let(Uri::parse); if (uri == currentBgmUri) return; currentBgmUri = uri; bgmPlayer.stop(); bgmPlayer.clearMediaItems(); if (uri != null) { bgmPlayer.setMediaItem(MediaItem.fromUri(uri)); bgmPlayer.prepare(); if (settings.bgmEnabled && narratorPlaying) bgmPlayer.play() } }
    fun playSfx(asset: ReaderAudioAsset?) { if (!settings.sfxEnabled || asset?.type != ReaderAudioAssetType.Sfx) return; val uri = asset.localUri.takeIf(String::isNotBlank)?.let(Uri::parse) ?: return; sfxPlayer.stop(); sfxPlayer.setMediaItem(MediaItem.fromUri(uri)); sfxPlayer.prepare(); sfxPlayer.volume = settings.sfxVolume; sfxPlayer.play() }
    fun onNarratorPlaying() { narratorPlaying = true; if (settings.bgmEnabled && currentBgmUri != null) bgmPlayer.play() }
    fun onNarratorPaused() { narratorPlaying = false; bgmPlayer.pause(); sfxPlayer.pause() }
    fun onNarratorStopped() { narratorPlaying = false; bgmPlayer.pause(); sfxPlayer.stop() }
    private fun saveAssets() { prefs.edit().putString("assets", JSONArray(assets.map { JSONObject().put("id", it.id).put("title", it.title).put("type", it.type.name).put("uri", it.localUri) }).toString()).apply() }
    private fun loadAssets(): List<ReaderAudioAsset> = runCatching { val a = JSONArray(prefs.getString("assets", "[]")); (0 until a.length()).map { val o = a.getJSONObject(it); ReaderAudioAsset(o.getString("id"), o.getString("title"), ReaderAudioAssetType.valueOf(o.getString("type")), o.getString("uri")) } }.getOrDefault(emptyList())
    override fun close() { bgmPlayer.release(); sfxPlayer.release() }
}
