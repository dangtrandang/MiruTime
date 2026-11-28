package dev.mirutime.app.features.audio

import android.content.Context
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import dev.mirutime.feature.reader.api.ReaderAudioPort
import dev.mirutime.feature.reader.api.ReaderAudioUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class ReaderAudioController(context: Context) : ReaderAudioPort, AutoCloseable {
    private val appContext = context.applicationContext
    private val audioAttributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
    private val bgmPlayer = ExoPlayer.Builder(appContext).build().apply { setAudioAttributes(audioAttributes, true); repeatMode = ExoPlayer.REPEAT_MODE_ALL }
    private val sfxPlayer = ExoPlayer.Builder(appContext).build().apply { setAudioAttributes(audioAttributes, true) }
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private var narratorPlaying = false
    private var currentBgmUri: Uri? = null
    private val _state = MutableStateFlow(ReaderAudioUiState())
    override val state: StateFlow<ReaderAudioUiState> = _state.asStateFlow()
    private var settings: ReaderAudioSettings = loadSettings()
        set(value) {
            field = value.normalized()
            prefs.edit().putBoolean(KEY_BGM_ENABLED, field.bgmEnabled).putBoolean(KEY_SFX_ENABLED, field.sfxEnabled).putFloat(KEY_BGM_VOLUME, field.bgmVolume).putFloat(KEY_SFX_VOLUME, field.sfxVolume).apply()
            bgmPlayer.volume = if (field.bgmEnabled) field.bgmVolume else 0f
            sfxPlayer.volume = if (field.sfxEnabled) field.sfxVolume else 0f
            if (!field.bgmEnabled) bgmPlayer.pause()
            _state.value = ReaderAudioUiState(field.bgmEnabled, field.sfxEnabled, field.bgmVolume, field.sfxVolume)
        }
    init { settings = settings }
    private fun loadSettings() = ReaderAudioSettings(prefs.getBoolean(KEY_BGM_ENABLED, false), prefs.getBoolean(KEY_SFX_ENABLED, false), prefs.getFloat(KEY_BGM_VOLUME, 0.18f), prefs.getFloat(KEY_SFX_VOLUME, 0.24f)).normalized()
    override fun setBgmEnabled(enabled: Boolean) { settings = settings.copy(bgmEnabled = enabled) }
    override fun setSfxEnabled(enabled: Boolean) { settings = settings.copy(sfxEnabled = enabled) }
    override fun setBgmVolume(volume: Float) { settings = settings.copy(bgmVolume = volume) }
    override fun setSfxVolume(volume: Float) { settings = settings.copy(sfxVolume = volume) }
    fun setBgm(asset: AudioAsset?) {
        require(asset == null || asset.type == ReaderAudioType.Bgm); require(asset == null || asset.approved)
        val uri = asset?.localUri?.takeIf(String::isNotBlank)?.let(Uri::parse); if (uri == currentBgmUri) return
        currentBgmUri = uri; bgmPlayer.stop(); bgmPlayer.clearMediaItems()
        if (uri != null) { bgmPlayer.setMediaItem(MediaItem.fromUri(uri)); bgmPlayer.prepare(); bgmPlayer.volume = if (settings.bgmEnabled) settings.bgmVolume else 0f; if (settings.bgmEnabled && narratorPlaying) bgmPlayer.play() }
    }
    fun playSfx(asset: AudioAsset?) {
        if (!settings.sfxEnabled || asset == null || !asset.approved) return
        require(asset.type == ReaderAudioType.Sfx); val uri = asset.localUri.takeIf(String::isNotBlank)?.let(Uri::parse) ?: return
        sfxPlayer.stop(); sfxPlayer.clearMediaItems(); sfxPlayer.setMediaItem(MediaItem.fromUri(uri)); sfxPlayer.prepare(); sfxPlayer.volume = settings.sfxVolume; sfxPlayer.play()
    }
    fun onNarratorPlaying() { narratorPlaying = true; if (settings.bgmEnabled && currentBgmUri != null) bgmPlayer.play() }
    fun onNarratorPaused() { narratorPlaying = false; bgmPlayer.pause(); sfxPlayer.pause() }
    fun onNarratorStopped() { narratorPlaying = false; bgmPlayer.pause(); sfxPlayer.stop() }
    fun onNarratorSeek() { sfxPlayer.stop() }
    fun onChapterChanged() { sfxPlayer.stop(); if (!narratorPlaying) bgmPlayer.pause() }
    override fun close() { bgmPlayer.release(); sfxPlayer.release() }
    private companion object { const val PREFS_NAME = "reader_audio"; const val KEY_BGM_ENABLED = "bgm_enabled"; const val KEY_SFX_ENABLED = "sfx_enabled"; const val KEY_BGM_VOLUME = "bgm_volume"; const val KEY_SFX_VOLUME = "sfx_volume" }
}
