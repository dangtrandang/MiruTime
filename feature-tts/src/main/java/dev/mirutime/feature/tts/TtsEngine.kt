package dev.mirutime.feature.tts

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import dev.mirutime.core.log.MiruLog
import java.util.Locale

interface TtsEngineListener {
    fun onReady(ok: Boolean)
    fun onStart(utteranceId: Int)
    fun onDone(utteranceId: Int)
    fun onError(utteranceId: Int?)
    fun onRangeStart(utteranceId: Int, start: Int, end: Int)

    /** Auxiliary engines finished scanning their voices. */
    fun onVoicesChanged() = Unit
}

/** Thin seam over the platform engine so controller state is unit-testable. */
interface TtsEngine {
    var listener: TtsEngineListener?
    val isReady: Boolean
    val voices: List<TtsVoice>
    val engines: List<TtsEngineInfo>
    val currentEngineId: String?
    val defaultEngineId: String?

    /** Re-reads the installed engines from the platform (no app restart). */
    fun refreshEngines()

    fun speak(text: String, utteranceId: Int, flush: Boolean = false): Boolean
    fun speak(
        text: String,
        utteranceId: Int,
        flush: Boolean = false,
        voiceIdOverride: String? = null,
    ): Boolean = speak(text, utteranceId, flush)

    /** Pre-warms up to 2 secondary TTS Pool slots so character lines switch in ~5-13ms. */
    fun warmVoices(voiceIds: List<String>) = Unit

    fun preview(text: String): Boolean
    fun stop()
    fun setVoice(name: String?): Boolean
    fun setRate(rate: Float)
    fun setPitch(pitch: Float)

    /** Recreates the platform engine; the listener reports readiness again. */
    fun selectEngine(engineId: String): Boolean
    fun restart()
    fun shutdown()
}

class AndroidTtsEngine(context: Context) : TtsEngine {
    private val appContext = context.applicationContext
    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var ready = false
    private var engineId: String? = null

    // Voices of the installed engines that are not current. TextToSpeech only
    // lists the voices of its own engine, so each auxiliary engine is queried
    // once and shut down again; the catalog keeps the metadata afterwards.
    private val auxiliaryLock = Any()
    private val auxiliaryVoices = HashMap<String, List<TtsVoice>>()
    private val auxiliaryRequested = HashSet<String>()
    private val auxiliaryEngines = HashMap<String, TextToSpeech>()

    override var listener: TtsEngineListener? = null

    override val isReady: Boolean
        get() = ready

    override val defaultEngineId: String?
        get() = Settings.Secure.getString(
            appContext.contentResolver,
            Settings.Secure.TTS_DEFAULT_SYNTH,
        )?.takeIf { it.isNotBlank() }

    override val currentEngineId: String?
        get() {
            val selected = engineId ?: defaultEngineId
            val installed = tts?.engines.orEmpty().map { it.name }
            return selected?.takeIf { installed.isEmpty() || it in installed }
                ?: installed.firstOrNull()
        }

    override val voices: List<TtsVoice>
        get() {
            val id = currentEngineId
            val current = tts?.voices.orEmpty()
                .filter { it.locale != null }
                .map { voice ->
                    TtsVoice(
                        id = voice.name,
                        name = voice.name,
                        locale = voice.locale,
                        quality = voice.quality,
                        engineId = id,
                        needsInternet = voice.isNetworkConnectionRequired,
                    )
                }
            val auxiliary = synchronized(auxiliaryLock) {
                auxiliaryVoices.mapValues { it.value }
            }
            return ttsVoiceCatalog(id, current, auxiliary)
        }

    override val engines: List<TtsEngineInfo>
        get() {
            val default = defaultEngineId
            return tts?.engines.orEmpty()
                .map { TtsEngineInfo(id = it.name, label = it.label, isDefault = it.name == default) }
                .sortedWith(compareBy({ !it.isDefault }, { it.label }))
        }

    override fun refreshEngines() {
        val platform = tts ?: return
        val installed = platform.engines.orEmpty().map { it.name }
        // Debug-only evidence: which engines the platform actually exposes to
        // this app (package visibility matters on Android 11+).
        MiruLog.d(
            "tts",
            "event=tts_engines count=${installed.size} ids=${installed.joinToString(",")}",
        )
        // The selected engine may have been uninstalled while the app was
        // running; fall back to the system engine instead of keeping a dead
        // package id in settings.
        val selected = engineId
        if (selected != null && installed.isNotEmpty() && selected !in installed) {
            initEngine(null)
            return
        }
        refreshAuxiliaryVoices()
        mainHandler.post { listener?.onVoicesChanged() }
    }

    private fun refreshAuxiliaryVoices() {
        val installed = tts?.engines.orEmpty().map { it.name }
        if (installed.isEmpty()) return
        val current = currentEngineId
        val missing = synchronized(auxiliaryLock) {
            installed.filter { it != current && it !in auxiliaryRequested }
        }
        missing.forEach(::loadAuxiliaryVoices)
        var removed = false
        synchronized(auxiliaryLock) {
            val keep = installed.toSet()
            auxiliaryRequested.retainAll(keep)
            if (auxiliaryVoices.keys.any { it !in keep }) {
                auxiliaryVoices.keys.retainAll(keep)
                removed = true
            }
            val stale = auxiliaryEngines.keys.filter { it !in keep }
            stale.forEach { id -> auxiliaryEngines.remove(id)?.shutdown() }
        }
        if (removed) mainHandler.post { listener?.onVoicesChanged() }
    }

    private fun loadAuxiliaryVoices(engine: String) {
        synchronized(auxiliaryLock) {
            if (!auxiliaryRequested.add(engine)) return
        }
        // TextToSpeech reports readiness asynchronously, so the callback needs
        // a holder instead of a self-reference in the constructor expression.
        val holder = arrayOfNulls<TextToSpeech>(1)
        val instance = TextToSpeech(
            appContext,
            { status ->
                val auxiliary = holder[0]
                val voices = if (status == TextToSpeech.SUCCESS) {
                    auxiliary?.voices.orEmpty()
                        .filter { it.locale != null }
                        .map { voice ->
                            TtsVoice(
                                id = voice.name,
                                name = voice.name,
                                locale = voice.locale,
                                quality = voice.quality,
                                engineId = engine,
                                needsInternet = voice.isNetworkConnectionRequired,
                            )
                        }
                } else {
                    emptyList()
                }
                synchronized(auxiliaryLock) {
                    auxiliaryEngines.remove(engine)
                    if (voices.isNotEmpty()) {
                        auxiliaryVoices[engine] = voices
                    } else {
                        // Allow a later refresh to retry a failed scan.
                        auxiliaryRequested.remove(engine)
                    }
                }
                MiruLog.d(
                    "tts",
                    "event=tts_engine_voices engine=$engine status=$status " +
                        "count=${voices.size} ids=${voices.joinToString(",") { it.id }}",
                )
                auxiliary?.shutdown()
                mainHandler.post { listener?.onVoicesChanged() }
            },
            engine,
        )
        holder[0] = instance
        synchronized(auxiliaryLock) {
            auxiliaryEngines[engine] = instance
        }
    }

    // Engine callbacks arrive on binder threads; the controller is main-confined.
    private val mainHandler = Handler(Looper.getMainLooper())

    // Diagnostic: the platform may deliver these on a binder thread, not Main.
    private fun logProgressThread(role: String, utteranceId: String?) {
        MiruLog.d(
            "tts",
            "event=tts-thread role=$role thread=${Thread.currentThread().name} " +
                "utterance=${utteranceId ?: "-"}",
        )
    }

    // Incremented on every init/shutdown: a late onInit from an old engine
    // must never mark the current (or a shut-down) engine ready.
    @Volatile
    private var engineGeneration = 0

    private var primaryVoiceName: String? = null
    private var currentRate: Float = 1f
    private var currentPitch: Float = 1f
    private var poolAccessClock: Long = 0L

    private class SecondaryPoolSlot(
        val voiceId: String,
        val generation: Int,
        var lastUsedSeq: Long,
    ) {
        var tts: TextToSpeech? = null
        var ready: Boolean = false
        var failed: Boolean = false
        val pendingSpeaks: ArrayDeque<() -> Unit> = ArrayDeque()
    }

    // Option B (3-instance TTS Pool): Slot 0 is primary `tts` (Narrator); up to
    // 2 secondary slots hold fixed character voices so dialogue switches never
    // call runtime setVoice/setPitch.
    private val secondarySlots = ArrayList<SecondaryPoolSlot>(MAX_SECONDARY_SLOTS)

    private val progress = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            logProgressThread("onStart", utteranceId)
            val value = utteranceId?.toIntOrNull() ?: return
            mainHandler.post { listener?.onStart(value) }
        }

        override fun onDone(utteranceId: String?) {
            logProgressThread("onDone", utteranceId)
            val value = utteranceId?.toIntOrNull() ?: return
            mainHandler.post { listener?.onDone(value) }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            logProgressThread("onError", utteranceId)
            // Preview ("tts-preview") and foreign ids must not fail the book.
            if (!shouldReportPlaybackError(utteranceId)) return
            val value = utteranceId?.toIntOrNull()
            mainHandler.post { listener?.onError(value) }
        }

        override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
            logProgressThread("onRangeStart", utteranceId)
            val value = utteranceId?.toIntOrNull() ?: return
            mainHandler.post { listener?.onRangeStart(value, start, end) }
        }
    }

    init {
        initEngine(null)
    }

    private fun initEngine(enginePackage: String?) {
        val generation = ++engineGeneration
        ready = false
        shutdownSecondaryPool()
        tts?.stop()
        tts?.shutdown()
        engineId = enginePackage
        tts = TextToSpeech(
            appContext,
            { status ->
                if (generation == engineGeneration) {
                    ready = status == TextToSpeech.SUCCESS
                    if (ready) {
                        tts?.language = Locale.getDefault()
                        tts?.setOnUtteranceProgressListener(progress)
                        refreshAuxiliaryVoices()
                    }
                    mainHandler.post { listener?.onReady(ready) }
                }
            },
            enginePackage,
        )
    }

    private fun stopSecondaryPool() {
        secondarySlots.forEach { slot ->
            slot.pendingSpeaks.clear()
            slot.tts?.stop()
        }
    }

    private fun shutdownSecondaryPool() {
        secondarySlots.forEach { slot ->
            slot.pendingSpeaks.clear()
            slot.tts?.stop()
            slot.tts?.shutdown()
            slot.tts = null
        }
        secondarySlots.clear()
    }

    private fun ensureSecondarySlot(targetVoiceId: String): SecondaryPoolSlot {
        secondarySlots.firstOrNull { it.voiceId == targetVoiceId && !it.failed }?.let { existing ->
            existing.lastUsedSeq = ++poolAccessClock
            return existing
        }
        secondarySlots.removeAll { it.failed }
        if (secondarySlots.size >= MAX_SECONDARY_SLOTS) {
            val victim = secondarySlots.minByOrNull { it.lastUsedSeq }
            if (victim != null) {
                victim.pendingSpeaks.clear()
                victim.tts?.stop()
                victim.tts?.shutdown()
                secondarySlots.remove(victim)
            }
        }
        val gen = engineGeneration
        val slot = SecondaryPoolSlot(
            voiceId = targetVoiceId,
            generation = gen,
            lastUsedSeq = ++poolAccessClock,
        )
        secondarySlots += slot
        val activePkg = engineId
        val holder = arrayOfNulls<TextToSpeech>(1)
        val instance = TextToSpeech(
            appContext,
            { status ->
                mainHandler.post {
                    if (gen != engineGeneration || slot !in secondarySlots) {
                        holder[0]?.shutdown()
                        return@post
                    }
                    val engine = holder[0]
                    val voiceObj = if (status == TextToSpeech.SUCCESS) {
                        engine?.voices?.firstOrNull { it.name == targetVoiceId && !it.isNetworkConnectionRequired }
                            ?: engine?.voices?.firstOrNull { it.name == targetVoiceId }
                    } else {
                        null
                    }
                    if (engine != null && voiceObj != null && engine.setVoice(voiceObj) == TextToSpeech.SUCCESS) {
                        engine.setSpeechRate(currentRate)
                        engine.setPitch(currentPitch)
                        engine.setOnUtteranceProgressListener(progress)
                        slot.ready = true
                        val pending = slot.pendingSpeaks.toList()
                        slot.pendingSpeaks.clear()
                        pending.forEach { it.invoke() }
                    } else {
                        slot.failed = true
                        val fallback = slot.pendingSpeaks.toList()
                        slot.pendingSpeaks.clear()
                        engine?.shutdown()
                        slot.tts = null
                        secondarySlots.remove(slot)
                        fallback.forEach { it.invoke() }
                    }
                }
            },
            activePkg,
        )
        holder[0] = instance
        slot.tts = instance
        return slot
    }

    override fun warmVoices(voiceIds: List<String>) {
        if (!ready) return
        val primary = primaryVoiceName ?: tts?.voice?.name ?: tts?.defaultVoice?.name
        voiceIds.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != primary }
            .distinct()
            .take(MAX_SECONDARY_SLOTS)
            .forEach { ensureSecondarySlot(it) }
    }

    override fun speak(text: String, utteranceId: Int, flush: Boolean): Boolean =
        speak(text, utteranceId, flush, voiceIdOverride = null)

    override fun speak(
        text: String,
        utteranceId: Int,
        flush: Boolean,
        voiceIdOverride: String?,
    ): Boolean {
        val queueMode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        val primary = primaryVoiceName ?: tts?.voice?.name ?: tts?.defaultVoice?.name
        val targetVoice = voiceIdOverride?.trim()?.takeIf { it.isNotEmpty() && it != primary }
        MiruLog.d("tts", "event=tts_speak_request utterance=$utteranceId flush=$flush override=${voiceIdOverride ?: "-"} target=${targetVoice ?: "primary"} ready=$ready secondary=${secondarySlots.joinToString(",") { "${it.voiceId}:${it.ready}" }}")
        if (targetVoice == null) {
            if (flush) stopSecondaryPool()
            return tts?.speak(text, queueMode, Bundle(), utteranceId.toString()) ==
                TextToSpeech.SUCCESS
        }

        if (flush) {
            tts?.stop()
            secondarySlots.forEach { other ->
                if (other.voiceId != targetVoice) {
                    other.pendingSpeaks.clear()
                    other.tts?.stop()
                }
            }
        }
        val slot = ensureSecondarySlot(targetVoice)
        if (slot.ready) {
            val ok = slot.tts?.speak(text, queueMode, Bundle(), utteranceId.toString()) ==
                TextToSpeech.SUCCESS
            MiruLog.d("tts", "event=tts_secondary_speak utterance=$utteranceId voice=${slot.voiceId} ok=$ok queue=$queueMode")
            if (ok) return true
        }
        if (!slot.failed) {
            slot.pendingSpeaks.addLast {
                if (slot.ready && slot.tts != null) {
                    val result = slot.tts?.speak(text, queueMode, Bundle(), utteranceId.toString())
                    MiruLog.d("tts", "event=tts_secondary_pending utterance=$utteranceId voice=${slot.voiceId} result=$result")
                } else {
                    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), utteranceId.toString())
                }
            }
            return true
        }
        return tts?.speak(text, queueMode, Bundle(), utteranceId.toString()) ==
            TextToSpeech.SUCCESS
    }

    // QUEUE_FLUSH: a test utterance must be heard now, not after the book queue.
    override fun preview(text: String): Boolean {
        stopSecondaryPool()
        return tts?.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), PREVIEW_UTTERANCE) ==
            TextToSpeech.SUCCESS
    }

    override fun stop() {
        stopSecondaryPool()
        tts?.stop()
    }

    override fun setVoice(name: String?): Boolean {
        val engine = tts ?: return false
        val voice = if (name == null) {
            engine.defaultVoice ?: engine.voices?.firstOrNull()
        } else {
            engine.voices?.firstOrNull { it.name == name }
        } ?: return false
        val ok = engine.setVoice(voice) == TextToSpeech.SUCCESS
        if (ok) {
            primaryVoiceName = voice.name
        }
        return ok
    }

    override fun setRate(rate: Float) {
        currentRate = rate
        tts?.setSpeechRate(rate)
        secondarySlots.forEach { if (it.ready) it.tts?.setSpeechRate(rate) }
    }

    override fun setPitch(pitch: Float) {
        currentPitch = pitch
        tts?.setPitch(pitch)
        secondarySlots.forEach { if (it.ready) it.tts?.setPitch(pitch) }
    }

    override fun selectEngine(engineId: String): Boolean {
        if (engineId.isBlank()) return false
        if (engineId == currentEngineId && ready) return true
        initEngine(engineId)
        return true
    }

    override fun restart() {
        initEngine(engineId)
    }

    override fun shutdown() {
        engineGeneration += 1
        shutdownSecondaryPool()
        tts?.stop()
        tts?.shutdown()
        tts = null
        ready = false
        synchronized(auxiliaryLock) {
            auxiliaryEngines.values.forEach { it.shutdown() }
            auxiliaryEngines.clear()
        }
    }

    private companion object {
        const val PREVIEW_UTTERANCE = "tts-preview"
        const val MAX_SECONDARY_SLOTS = 2
    }
}

/** Only a real playback utterance id may fail the active session. */
internal fun shouldReportPlaybackError(utteranceId: String?): Boolean =
    utteranceId?.toIntOrNull() != null
