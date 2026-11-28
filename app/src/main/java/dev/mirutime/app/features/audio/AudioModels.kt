package dev.mirutime.app.features.audio

/** Audio that has been approved for use by the reader. */
enum class ReaderAudioType { Bgm, Sfx }

data class AudioAsset(
    val id: String,
    val title: String,
    val type: ReaderAudioType,
    val localUri: String,
    val creator: String = "",
    val sourceUrl: String = "",
    val license: String = "",
    val attribution: String = "",
    val approved: Boolean = false,
)

data class AudioCue(
    val id: String,
    val chapterUrl: String,
    val assetId: String,
    val type: ReaderAudioType,
    val blockIndex: Int,
    val startOffset: Int = 0,
    val endOffset: Int? = null,
    val volume: Float = 0.18f,
    val fadeMs: Long = 400L,
)

data class ReaderAudioSettings(
    val bgmEnabled: Boolean = false,
    val sfxEnabled: Boolean = false,
    val bgmVolume: Float = 0.18f,
    val sfxVolume: Float = 0.24f,
) {
    fun normalized(): ReaderAudioSettings = copy(
        bgmVolume = bgmVolume.coerceIn(0f, 1f),
        sfxVolume = sfxVolume.coerceIn(0f, 1f),
    )
}
