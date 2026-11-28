package dev.mirutime.feature.tts

import android.os.SystemClock
import dev.mirutime.app.features.reader.document.BlockId
import dev.mirutime.app.features.reader.document.BlockKind
import dev.mirutime.app.features.reader.document.ReaderBlock
import dev.mirutime.app.features.reader.document.ReaderDocument
import dev.mirutime.core.log.MiruLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class TtsStatus { Idle, Loading, Playing, Paused, Failed }

/** Chapter hand-off the reader must resolve; the controller has no chapter list. */
enum class TtsChapterDirection { Next, Previous }

/**
 * Text the rich TTS player renders. The reader parses the chapter, so it
 * publishes the spoken sentence, its paragraph and the counterpart translation
 * here; the in-app player and the system overlay then show the same plate.
 */
data class TtsPlayerText(
    val sentence: String? = null,
    val paragraph: String? = null,
    val counterpart: String? = null,
    val sentenceHighlightStart: Int = 0,
    val sentenceHighlightEnd: Int = 0,
    val chapterPercent: Int = 0,
    val glowColorArgb: Long = 0L,
)

data class TtsState(
    val status: TtsStatus = TtsStatus.Idle,
    val currentChunk: Int = 0,
    val chunkCount: Int = 0,
    val blockId: BlockId? = null,
    val sentenceIndex: Int = 0,
    val rangeStart: Int = 0,
    val rangeEnd: Int = 0,
    val translated: Boolean = false,
    val isSummary: Boolean = false,
    val atEnd: Boolean = false,
    /** NoveLA-style estimate; zero until the chunk text is loaded. */
    val estimatedTotalSeconds: Int = 0,
    val estimatedRemainingSeconds: Int = 0,
    val message: String? = null,
    val speakerName: String? = null,
)

/**
 * Small in-app TTS player. It uses the platform engine, speaks stable
 * TtsChunker units, and exposes the current chunk/range for highlight.
 * The cursor is persisted so a process death restores a paused position.
 * Foreground playback/MediaSession/floating overlay are a later layer.
 */
class TtsController(
    private val engine: TtsEngine,
    private val scope: CoroutineScope,
    private val sessions: TtsSessionStore = InMemoryTtsSessionStore(),
    private val settingsStore: TtsSettingsStore = InMemoryTtsSettingsStore(),
    /** Monotonic clock; tests inject the virtual scheduler time. */
    private val now: () -> Long = { SystemClock.elapsedRealtime() },
    private val voicePreviewer: TtsVoicePreviewer = NoopTtsVoicePreviewer,
    private val speakerSwitchPauseMs: Long = DEFAULT_SPEAKER_SWITCH_PAUSE_MS,
) : TtsHandoffSource {
    private val _state = MutableStateFlow(TtsState())
    override val state: StateFlow<TtsState> = _state.asStateFlow()

    private val _settings = MutableStateFlow(settingsStore.load().sanitized())
    val settings: StateFlow<TtsSettings> = _settings.asStateFlow()

    private val _capabilities = MutableStateFlow(TtsCapabilities())
    val capabilities: StateFlow<TtsCapabilities> = _capabilities.asStateFlow()

    // Conflated: a second arrow tap must not be dropped while the collector is
    // still starting the first hand-off. The latest direction is what the user
    // asked for, so dropping the older one is correct.
    private val _chapterRequests = MutableSharedFlow<TtsChapterDirection>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * Emitted when playback needs the reader to open another chapter (manual
     * skip or auto-next). The reader owns the chapter list, loads the document
     * and calls [play] so the controller never guesses what comes next.
     */
    override val chapterRequests: SharedFlow<TtsChapterDirection> = _chapterRequests.asSharedFlow()

    private val _sleepTimer = MutableStateFlow<TtsSleepTimerState?>(null)
    /** Running sleep timer, or null. A tick updates only [TtsSleepTimerState.remainingSeconds]. */
    val sleepTimer: StateFlow<TtsSleepTimerState?> = _sleepTimer.asStateFlow()

    private val _playerText = MutableStateFlow(TtsPlayerText())

    /**
     * Text the rich player shows. The reader owns the document, so it publishes
     * the current sentence/paragraph here instead of passing text through a
     * service intent; the overlay renders the same plate as the in-app player.
     */
    val playerText: StateFlow<TtsPlayerText> = _playerText.asStateFlow()

    fun currentChunkText(): String? = chunks.getOrNull(current)?.text

    fun updatePlayerText(value: TtsPlayerText) {
        _playerText.value = value
    }

    /** Stops playback after [minutes]. Setting a new timer replaces the old one. */
    fun setSleepTimer(minutes: Int) {
        if (!sleepTimerAvailable()) return
        clearSleepTimer()
        val seconds = clampSleepTimerMinutes(minutes) * 60
        sleepDeadline = now() + seconds * 1000L
        _sleepTimer.value = TtsSleepTimerState(
            mode = TtsSleepTimerMode.Minutes,
            remainingSeconds = seconds,
            totalSeconds = seconds,
            endsAtEpochMillis = System.currentTimeMillis() + seconds * 1000L,
        )
        startSleepTicker()
    }

    /** Stops at the end of the [chapters]th chapter counted from now. */
    fun setSleepTimerChapters(chapters: Int) {
        if (!sleepTimerAvailable()) return
        clearSleepTimer()
        val count = clampSleepTimerChapters(chapters)
        _sleepTimer.value = TtsSleepTimerState(
            mode = TtsSleepTimerMode.Chapters,
            chaptersRemaining = count,
            chaptersTotal = count,
        )
    }

    fun cancelSleepTimer() {
        clearSleepTimer()
    }

    /** A timer makes sense only while a TTS session exists and can still stop. */
    private fun sleepTimerAvailable(): Boolean =
        chunks.isNotEmpty() &&
            _state.value.status != TtsStatus.Idle &&
            _state.value.status != TtsStatus.Failed

    private fun clearSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        sleepDeadline = 0L
        _sleepTimer.value = null
    }

    private fun startSleepTicker() {
        sleepTimerJob = scope.launch {
            while (true) {
                val left = ((sleepDeadline - now()) / 1000L).coerceAtLeast(0L).toInt()
                val current = _sleepTimer.value ?: return@launch
                if (current.mode == TtsSleepTimerMode.Minutes &&
                    current.remainingSeconds != left
                ) {
                    _sleepTimer.value = current.copy(remainingSeconds = left)
                }
                if (left <= 0) {
                    // resetPlayback drops a hand-off that was requested just
                    // before the deadline, so waiting for Loading is unnecessary.
                    _sleepTimer.value = null
                    resetPlayback(clearSession = false)
                    return@launch
                }
                delay(250)
            }
        }
    }

    /**
     * True only while the pending chapter request came from the queue finishing
     * the chapter (auto-next). A manual skip clears it first, so the reader
     * never marks a chapter read the user skipped through (FR-082/FR-083).
     */
    @Volatile
    override var chapterEndedNaturally: Boolean = false
        private set

    private var ready = false
    private var pending: (() -> Unit)? = null
    private var chunks: List<TtsChunk> = emptyList()
    private var summaryPlayback = false
    private var sessionDocument: ReaderDocument? = null
    private var sessionSpoken: Map<Int, String> = emptyMap()
    // Language of the current session. Translation is a page-level decision:
    // parallel ORIGINAL_FIRST passes an empty translation map. A partially
    // translated page keeps this flag for the whole session by design.
    private var sessionTranslated = false
    // Suffix sums of chunk text lengths: suffix[i] is "characters from chunk i
    // to the end". Rebuilt only when chunks change, so the timer estimate is
    // O(1) on every chunk/range update.
    private var chunkCharSuffix: IntArray = IntArray(0)
    private var current = 0
    private var active = false
    // Platform utterance ids are unique per queue (not chunk indexes), so a
    // late callback from a stopped queue cannot be mistaken for the current
    // one. Cleared whenever the queue is paused/skipped/replaced.
    private val utteranceChunks = java.util.concurrent.ConcurrentHashMap<Int, Int>()
    private var nextUtteranceId = 0
    private var queuedUpTo = -1
    private var speakerSwitchJob: Job? = null
    private val chapterVoicePlans = java.util.concurrent.ConcurrentHashMap<String, TtsChapterVoicePlan>()
    private var bookUrl = ""
    private var chapterIndex = 0
    private var voiceId: String? = _settings.value.voiceId
    private var speed = _settings.value.speed
    private var pitch = _settings.value.pitch
    // Language slot the engine was last configured for, null until the first
    // apply. Settings edits come through updateSettings(), so a seek inside the
    // same slot must not reload prefs or re-hit the TTS binders.
    private var appliedVoiceSlot: Boolean? = null
    private var sleepTimerJob: Job? = null
    private var sleepDeadline = 0L
    // Set when a chapter hand-off is requested and not yet applied. Stop, pause,
    // timer, close and explicit starts clear it, so a stale request can never
    // resurrect playback.
    private val _handoffPendingState = MutableStateFlow(false)
    override val handoffPendingState: StateFlow<Boolean> = _handoffPendingState.asStateFlow()
    private var handoffPending: Boolean
        get() = _handoffPendingState.value
        set(value) { _handoffPendingState.value = value }
    private var handoffTimeout: Job? = null

    /** True while a chapter hand-off is between the request and its document. */
    val isHandoffPending: Boolean
        get() = handoffPending

    // Snapshot for the reader's revert: stop() clears the persisted session, so
    // the last spoken cursor would otherwise be lost.
    private var _lastStoppedSession: TtsSession? = null

    /** Last session captured by a user Stop; null after a new start/resume. */
    override val lastStoppedSession: TtsSession?
        get() = _lastStoppedSession

    /**
     * Language the live session speaks; null when there is no session. The
     * reader compares the language the page wants with this one, so a settings
     * switch restarts the speech instead of waiting for the next session.
     */
    override val sessionLanguage: TtsLanguage?
        get() = when (_state.value.status) {
            TtsStatus.Idle, TtsStatus.Failed -> null
            else -> if (sessionTranslated) TtsLanguage.Translation else TtsLanguage.Original
        }

    /** Plays temporary summary text without saving a chapter cursor or navigating chapters.
     * Replaces current speech; the previous saved chapter can be restored explicitly.
     * Uses the configured translation voice by default; if unset, the normal
     * translation-voice fallback applies and the locale is not guaranteed.
     */
    fun playSummary(text: String, language: TtsLanguage = TtsLanguage.Translation) {
        if (text.isBlank()) return
        val id = BlockId("tts://summary", 0)
        val document = ReaderDocument("", id.chapterUrl, 0, "", listOf(
            ReaderBlock(id, BlockKind.Paragraph, text),
        ))
        val next = TtsChunker.chunks(document)
        if (next.isEmpty()) return
        // Preserve the replaced chapter as paused before switching modes.
        persist(wasPlaying = false, immediate = true)
        voicePreviewer.stop()
        handoffPending = false
        handoffTimeout?.cancel()
        handoffTimeout = null
        clearSleepTimer()
        stopInternal(keepStatus = true)
        pending = null
        summaryPlayback = true
        chapterEndedNaturally = false
        sessionTranslated = language == TtsLanguage.Translation
        applySavedSettings(sessionTranslated)
        chunks = next
        sessionDocument = document
        sessionSpoken = emptyMap()
        rebuildChunkCharStats()
        bookUrl = ""
        chapterIndex = 0
        current = 0
        active = true
        if (!ready) {
            setState(chunkState(current, TtsStatus.Loading))
            pending = { speakFrom(current) }
        } else {
            speakFrom(current)
        }
    }

    fun play(
        document: ReaderDocument,
        translations: Map<Int, String> = emptyMap(),
        language: TtsLanguage = TtsLanguage.from(translations),
    ) {
        playFrom(document, translations, blockIndex = null, language = language)
    }

    /**
     * Starts at the first spoken chunk at or after [blockIndex]. The reader
     * passes its visible anchor, so "Start here" never jumps back to the
     * chapter top. A null blockIndex keeps the ordinary chapter start.
     */
    fun playFrom(
        document: ReaderDocument,
        translations: Map<Int, String> = emptyMap(),
        blockIndex: Int?,
        charOffset: Int = 0,
        language: TtsLanguage = TtsLanguage.from(translations),
    ) {
        voicePreviewer.stop()
        handoffPending = false
        handoffTimeout?.cancel()
        handoffTimeout = null
        _lastStoppedSession = null
        val spoken = sessionTranslations(language, translations)
        val next = TtsChunker.chunks(
            document = document,
            translations = spoken,
            translationOnly = language == TtsLanguage.Translation,
            dialogueSpansByBlock = dialogueSpansFor(document.chapterUrl),
        )
        if (next.isEmpty()) {
            setState(TtsState(status = TtsStatus.Failed, message = "Nothing to read"))
            return
        }
        // A session speaks one language: the caller decides from the page mode,
        // not from whichever block happens to be first.
        sessionTranslated = language == TtsLanguage.Translation
        applySavedSettings(sessionTranslated)
        stopInternal(keepStatus = true)
        summaryPlayback = false
        chunks = next
        sessionDocument = document
        sessionSpoken = spokenSnapshot(spoken)
        rebuildChunkCharStats()
        bookUrl = document.bookUrl
        chapterIndex = document.chapterIndex
        current = if (blockIndex == null) 0 else ttsStartIndex(next, blockIndex, charOffset)
        active = true
        MiruLog.event(
            "tts",
            "play",
            "chunks" to next.size,
            "chapter" to document.chapterIndex,
            "block" to blockIndex,
            "startChunk" to current,
            "translated" to sessionTranslated,
            "voice" to voiceId,
        )
        persist(wasPlaying = true, immediate = true, background = true)
        if (!ready) {
            setState(chunkState(current, TtsStatus.Loading))
            pending = { speakFrom(current) }
        } else {
            speakFrom(current)
        }
    }

    /**
     * Moves the cursor to [blockIndex] while keeping the transport state: a
     * paused session only moves its cursor/highlight and stays paused, while a
     * playing one re-queues from the new block. The mini player's paragraph
     * arrows use this so a pause is never silently undone (FR-051).
     */
    fun seekToBlock(
        document: ReaderDocument,
        translations: Map<Int, String> = emptyMap(),
        blockIndex: Int,
        charOffset: Int = 0,
        language: TtsLanguage = TtsLanguage.from(translations),
    ) {
        if (_state.value.status != TtsStatus.Paused) {
            val spoken = if (language == TtsLanguage.Original) emptyMap() else translations
            val canFastSeek = _state.value.status == TtsStatus.Playing &&
                !handoffPending &&
                ready &&
                chunks.isNotEmpty() &&
                sessionLanguage == language &&
                document == sessionDocument &&
                spoken == sessionSpoken
            if (canFastSeek) {
                voicePreviewer.stop()
                _lastStoppedSession = null
                val target = ttsStartIndex(chunks, blockIndex, charOffset)
                MiruLog.event(
                    "tts",
                    "seek",
                    "chunks" to chunks.size,
                    "chapter" to document.chapterIndex,
                    "block" to blockIndex,
                    "startChunk" to target,
                    "fast" to true,
                )
                speakFrom(target)
                return
            }
            playFrom(document, translations, blockIndex, charOffset, language)
            return
        }
        val spoken = sessionTranslations(language, translations)
        val next = TtsChunker.chunks(
            document = document,
            translations = spoken,
            translationOnly = language == TtsLanguage.Translation,
            dialogueSpansByBlock = dialogueSpansFor(document.chapterUrl),
        )
        if (next.isEmpty()) {
            setState(TtsState(status = TtsStatus.Failed, message = "Nothing to read"))
            return
        }
        sessionTranslated = language == TtsLanguage.Translation
        // Same slot = same voice/engine/speed, already applied: a paused chapter
        // crossing must not reload settings or hit the engine binders again.
        if (appliedVoiceSlot != sessionTranslated) applySavedSettings(sessionTranslated)
        stopInternal(keepStatus = true)
        pending = null
        summaryPlayback = false
        chunks = next
        sessionDocument = document
        sessionSpoken = spokenSnapshot(spoken)
        rebuildChunkCharStats()
        bookUrl = document.bookUrl
        chapterIndex = document.chapterIndex
        current = ttsStartIndex(next, blockIndex, charOffset)
        active = false
        MiruLog.event(
            "tts",
            "seek",
            "chunks" to next.size,
            "chapter" to document.chapterIndex,
            "block" to blockIndex,
            "startChunk" to current,
        )
        // Never starts speech: resume() is what moves a paused session.
        setState(chunkState(current, TtsStatus.Paused))
        persist(wasPlaying = false, immediate = true)
    }

    /**
     * Rebuilds chunks from the current document/translation state and restores
     * a paused cursor. Never starts speech, even if the session was playing.
     */
    fun restore(
        document: ReaderDocument,
        translations: Map<Int, String> = emptyMap(),
        session: TtsSession,
        language: TtsLanguage = TtsLanguage.from(translations),
    ): Boolean {
        if (document.chapterUrl != session.chapterUrl) return false
        if (document.chapterIndex != session.chapterIndex) return false
        val spoken = sessionTranslations(language, translations)
        val next = TtsChunker.chunks(
            document = document,
            translations = spoken,
            translationOnly = language == TtsLanguage.Translation,
            dialogueSpansByBlock = dialogueSpansFor(document.chapterUrl),
        )
        val cursor = resolveTtsCursor(next, session) ?: return false
        stopInternal(keepStatus = true)
        pending = null
        summaryPlayback = false
        chunks = next
        sessionDocument = document
        sessionSpoken = spokenSnapshot(spoken)
        rebuildChunkCharStats()
        bookUrl = document.bookUrl.ifBlank { session.bookUrl }
        chapterIndex = document.chapterIndex
        current = cursor
        active = false
        sessionTranslated = language == TtsLanguage.Translation
        val restoredSelection = sessionVoiceSelection(_settings.value, sessionTranslated)
        // The engine belongs to the session's slot, not to the original one:
        // a translated session must speak with the translated engine.
        applyEngine(restoredSelection.engineId)
        // A saved session keeps its voice only while it speaks the same
        // language. Switching parallel order must pick the new language's slot.
        val sameLanguage = session.translated == sessionTranslated
        voiceId = if (sameLanguage) {
            session.voiceId ?: restoredSelection.voiceId
        } else {
            restoredSelection.voiceId
        }
        speed = clampTtsSpeed(session.speed)
        pitch = clampTtsPitch(session.pitch)
        applyPlaybackSettings()
        MiruLog.event(
            "tts",
            "restore",
            "translated" to sessionTranslated,
            "voice" to voiceId,
        )
        setState(chunkState(cursor, TtsStatus.Paused))
        persist(wasPlaying = false, immediate = true)
        return true
    }

    /**
     * True only while the pause came from audio-focus loss (call, navigation
     * prompt). Every explicit pause path — notification, headset media button,
     * becoming-noisy, user — clears it, so a later focus gain can never undo a
     * user pause (FR-045/FR-046).
     */
    @Volatile
    var pausedByFocusLoss: Boolean = false
        private set

    fun pause() {
        MiruLog.event("tts", "pause-request", "source" to "user")
        pausedByFocusLoss = false
        pauseInternal(cancelSleepTimer = true)
    }

    /** Pause caused by a transient audio-focus loss; a focus gain may resume it. */
    fun pauseForFocusLoss() {
        if (!active && _state.value.status != TtsStatus.Loading) return
        MiruLog.event("tts", "pause-request", "source" to "focus")
        pausedByFocusLoss = true
        pauseInternal(cancelSleepTimer = false)
    }

    /**
     * Pause not initiated by the user (headphone unplugged, service teardown).
     * The sleep timer keeps running: the user did not ask to cancel it.
     */
    fun pauseFromSystem() {
        MiruLog.event("tts", "pause-request", "source" to "system")
        pauseInternal(cancelSleepTimer = false)
    }

    private fun pauseInternal(cancelSleepTimer: Boolean) {
        handoffPending = false
        if (cancelSleepTimer) clearSleepTimer()
        if (!active && _state.value.status != TtsStatus.Loading) return
        pending = null
        invalidateUtterances()
        engine.stop()
        active = false
        setState(_state.value.copy(status = TtsStatus.Paused))
        persist(wasPlaying = false, immediate = true)
    }

    override fun resume() {
        voicePreviewer.stop()
        handoffPending = false
        _lastStoppedSession = null
        pausedByFocusLoss = false
        if (chunks.isEmpty()) return
        active = true
        applyPlaybackSettings()
        persist(wasPlaying = true, immediate = true, background = true)
        if (!ready) {
            setState(chunkState(current, TtsStatus.Loading))
            pending = { speakFrom(current) }
            return
        }
        speakFrom(current)
    }

    /**
     * Stops the platform queue and resumes at the neighbouring chunk. While
     * paused the cursor still moves (and persists) without speaking; at an
     * edge the current chunk is restarted only when speech is already active.
     */
    fun skipNextChunk() = skipChunkBy(1)

    fun skipPreviousChunk() = skipChunkBy(-1)

    /**
     * Stops the current utterance immediately and asks the reader to load the
     * next/previous chapter. The reader calls [play] on the new document, so a
     * failed navigation can never leave the old chapter speaking in parallel.
     */
    fun skipNextChapter() = requestChapter(TtsChapterDirection.Next)

    fun skipPreviousChapter() = requestChapter(TtsChapterDirection.Previous)

    private fun skipChunkBy(delta: Int) {
        if (chunks.isEmpty()) return
        invalidateUtterances()
        val target = (current + delta).coerceIn(0, chunks.lastIndex)
        if (target == current) {
            if (active && ready) speakFrom(current)
            return
        }
        current = target
        if (active) {
            if (ready) {
                speakFrom(target)
            } else {
                setState(chunkState(target, TtsStatus.Loading))
                pending = { speakFrom(target) }
            }
        } else {
            setState(chunkState(target, TtsStatus.Paused))
            persist(wasPlaying = false, immediate = true)
        }
    }

    private fun requestChapter(direction: TtsChapterDirection) {
        if (chunks.isEmpty() || summaryPlayback) return
        // Manual skip: never a natural end, even when the cursor sits on the
        // last chunk (atEnd would be true there anyway).
        chapterEndedNaturally = false
        active = false
        pending = null
        // Mark the hand-off before the Paused state reaches the service: the
        // service keeps its wake lock while a hand-off is pending.
        handoffPending = true
        invalidateUtterances()
        engine.stop()
        // Keep the old cursor paused so a rejected request can resume it.
        setState(chunkState(current, TtsStatus.Paused))
        persist(wasPlaying = false, immediate = true)
        requestHandoff(direction)
    }

    private fun requestHandoff(direction: TtsChapterDirection) {
        handoffPending = true
        _chapterRequests.tryEmit(direction)
        handoffTimeout?.cancel()
        handoffTimeout = scope.launch {
            delay(HandoffTimeoutMs)
            if (!handoffPending) return@launch
            // No chapter arrived: drop the pending hand-off instead of holding
            // Loading (and the service wake lock) forever.
            handoffPending = false
            if (_state.value.status == TtsStatus.Paused || _state.value.status == TtsStatus.Loading) {
                setState(chunkState(current, TtsStatus.Paused))
                persist(wasPlaying = false, immediate = true)
            }
            MiruLog.w("tts", "event=tts-handoff-timeout")
        }
    }

    fun toggle(
        document: ReaderDocument,
        translations: Map<Int, String> = emptyMap(),
        language: TtsLanguage = TtsLanguage.from(translations),
    ) {
        when (_state.value.status) {
            TtsStatus.Playing, TtsStatus.Loading -> pause()
            // A paused session resumes only while it speaks the same language:
            // a settings switch must not resume the old text in the old voice.
            TtsStatus.Paused -> if (language != sessionLanguage) {
                playFrom(
                    document = document,
                    translations = translations,
                    blockIndex = chunks.getOrNull(current)?.blockId?.index,
                    language = language,
                )
            } else {
                resume()
            }
            else -> play(document, translations, language)
        }
    }

    /**
     * Starts speech on a chapter the reader loaded for a [chapterRequests]
     * hand-off. A request is consumed only once: Stop, Pause, a new start or
     * the sleep timer clears it, so a stale hand-off cannot resurrect playback.
     */
    override fun playHandoff(
        document: ReaderDocument,
        translations: Map<Int, String>,
        language: TtsLanguage,
    ): Boolean {
        if (!handoffPending) return false
        handoffPending = false
        handoffTimeout?.cancel()
        handoffTimeout = null
        play(document, translations, language)
        return true
    }

    override fun stop() {
        _lastStoppedSession = if (summaryPlayback) null else sessions.load()
        clearSleepTimer()
        resetPlayback(clearSession = !summaryPlayback)
    }

    private fun resetPlayback(clearSession: Boolean) {
        handoffPending = false
        handoffTimeout?.cancel()
        handoffTimeout = null
        pausedByFocusLoss = false
        active = false
        pending = null
        invalidateUtterances()
        engine.stop()
        // Persist before chunks/bookUrl are cleared, or the cursor is lost.
        if (!clearSession) persist(wasPlaying = false, immediate = true)
        chunks = emptyList()
        sessionDocument = null
        sessionSpoken = emptyMap()
        chunkCharSuffix = IntArray(0)
        current = 0
        sessionTranslated = false
        bookUrl = ""
        chapterIndex = 0
        if (clearSession) {
            summaryPlayback = false
            sessions.clear(immediate = true)
        }
        setState(TtsState(status = TtsStatus.Idle))
    }

    fun close() {
        handoffPending = false
        handoffTimeout?.cancel()
        handoffTimeout = null
        clearSleepTimer()
        active = false
        pending = null
        invalidateUtterances()
        engine.stop()
        engine.shutdown()
        voicePreviewer.shutdown()
        ready = false
        publishCapabilities()
    }

    /**
     * Persists and applies immediately; a restored session still wins later.
     * The UI calls this on release, so voice/rate/pitch changes stop and
     * re-queue the current chunk while appearance-only fields never interrupt
     * speech. An engine switch re-initializes and resumes the same chunk.
     */
    fun updateSettings(settings: TtsSettings) {
        val previous = _settings.value
        val sanitized = settings.sanitized()
        // The session speaks one language: edits apply to that slot.
        val previousSelection = previous.sanitized().voiceForSession(sessionTranslated)
        val nextSelection = sanitized.voiceForSession(sessionTranslated)
        // Only the slot this session speaks can affect playback: editing the
        // other language's voice must not restart the current chunk.
        val playbackChanged = ttsPlaybackChanged(previous, sanitized, sessionTranslated)
        val engineChanged = previousSelection.engineId != nextSelection.engineId
        _settings.value = sanitized
        settingsStore.save(sanitized)
        voiceId = nextSelection.voiceId
        speed = sanitized.speed
        pitch = sanitized.pitch

        if (engineChanged) {
            val wasActive = active
            invalidateUtterances()
            engine.stop()
            if (wasActive) {
                setState(chunkState(current, TtsStatus.Loading))
                pending = { speakFrom(current) }
            }
            val reinitializing = applyEngine(nextSelection.engineId)
            if (!reinitializing) {
                // Already on the requested engine (e.g. explicit default id);
                // no readiness callback will arrive, so resume now.
                pending = null
                applyPlaybackSettings()
                if (wasActive) speakFrom(current)
            }
        } else if (playbackChanged) {
            applyPlaybackSettings()
            if (active && ready && _state.value.status == TtsStatus.Playing) {
                speakFrom(current)
            }
        }
        refreshTimeEstimate()
        publishCapabilities()
    }

    override fun switchLanguage(
        document: ReaderDocument,
        translations: Map<Int, String>,
        blockIndex: Int,
        language: TtsLanguage,
    ) {
        seekToBlock(document, translations, blockIndex, charOffset = 0, language = language)
    }

    fun resetSettings() {
        updateSettings(TtsSettings())
    }

    /**
     * Re-discovers installed engines (including ones installed while the app
     * is running). The voice picker calls this on open, so the catalog never
     * needs an app restart or a hardcoded engine list.
     */
    fun refreshEngines() {
        engine.refreshEngines()
        publishCapabilities()
    }

    /** Short sample with the current voice/rate/pitch; pauses a live reading. */
    fun testUtterance(text: String) {
        if (!ready) {
            setState(
                _state.value.copy(
                    status = TtsStatus.Failed,
                    message = "TTS unavailable",
                ),
            )
            return
        }
        if (active) pauseFromSystem()
        applyPlaybackSettings()
        engine.preview(text)
    }

    /** Retries after a failure; re-creates the engine when it never came up. */
    fun retry() {
        if (chunks.isEmpty()) {
            setState(TtsState())
            return
        }
        applySavedSettings(sessionTranslated)
        invalidateUtterances()
        setState(chunkState(current, TtsStatus.Loading))
        if (ready) {
            speakFrom(current)
        } else {
            pending = { speakFrom(current) }
            engine.restart()
        }
    }

    /**
     * Publishes or updates the character-voice dialogue map for a chapter.
     * When that chapter is already loaded in an active or paused session, its
     * chunks are rebuilt around the live cursor so newly analyzed chapters or
     * voice changes apply without restarting from the top.
     */
    fun setChapterVoicePlan(plan: TtsChapterVoicePlan) {
        if (plan.chapterUrl.isBlank()) return
        val previous = chapterVoicePlans.put(plan.chapterUrl, plan)
        if (previous == plan) return
        if (chapterVoicePlans.size > 12) {
            val keep = sessionDocument?.chapterUrl
            chapterVoicePlans.keys.firstOrNull { it != plan.chapterUrl && it != keep }
                ?.let(chapterVoicePlans::remove)
        }
        val doc = sessionDocument ?: return
        if (summaryPlayback || doc.chapterUrl != plan.chapterUrl || chunks.isEmpty()) return
        val liveChunk = chunks.getOrNull(current) ?: return
        val liveOffset = _state.value.rangeStart.takeIf { it >= liveChunk.startOffset }
            ?: liveChunk.startOffset
        val next = TtsChunker.chunks(
            document = doc,
            translations = sessionSpoken,
            translationOnly = sessionTranslated,
            dialogueSpansByBlock = plan.spansByBlock,
        )
        if (next.isEmpty() || next == chunks) return
        val newCursor = ttsStartIndex(next, liveChunk.blockId.index, liveOffset)
        chunks = next
        rebuildChunkCharStats()
        current = newCursor
        if (active && ready && _state.value.status == TtsStatus.Playing) {
            speakFrom(newCursor)
        } else if (_state.value.status == TtsStatus.Paused) {
            setState(chunkState(newCursor, TtsStatus.Paused))
        }
    }

    private fun dialogueSpansFor(chapterUrl: String): Map<Int, List<TtsDialogueSpan>> =
        chapterVoicePlans[chapterUrl]?.spansByBlock.orEmpty()

    private fun warmUpcomingVoices(fromIndex: Int) {
        if (chunks.isEmpty()) return
        val upcoming = ArrayList<String>(2)
        for (i in fromIndex..minOf(fromIndex + 24, chunks.lastIndex)) {
            val v = chunks[i].voiceId ?: continue
            if (v !in upcoming) {
                upcoming += v
                if (upcoming.size >= 2) break
            }
        }
        if (upcoming.isNotEmpty()) {
            engine.warmVoices(upcoming)
        }
    }

    private fun speakFrom(index: Int) {
        if (!ready || chunks.isEmpty()) return
        invalidateUtterances()
        current = index.coerceIn(0, chunks.lastIndex)
        active = true
        setState(chunkState(current, TtsStatus.Playing))
        // Persist before the platform callback so skipping cannot lose the
        // cursor if speech never starts (engine race, process death).
        persist(wasPlaying = true, immediate = true, background = true)
        engine.stop()
        warmUpcomingVoices(current)
        val end = minOf(current + LOOKAHEAD_CHUNKS - 1, chunks.lastIndex)
        enqueueRange(current, end, flushFirst = true)
    }

    private fun enqueueRange(startIndex: Int, endIndex: Int, flushFirst: Boolean): Boolean {
        val anchorChunk = chunks.getOrNull(startIndex) ?: return false
        val anchorVoice = anchorChunk.voiceId
        val anchorSpeaker = anchorChunk.speakerKey
        MiruLog.d("tts", "event=tts_enqueue_voice start=$startIndex voice=${anchorVoice ?: "primary"} speaker=${anchorSpeaker ?: "narrator"} text=${anchorChunk.text.take(36)}")
        MiruLog.d(
            "tts",
            "event=tts_enqueue start=$startIndex end=$endIndex flush=$flushFirst total=${chunks.size}",
        )
        for (i in startIndex..endIndex) {
            val candidate = chunks[i]
            // Never QUEUE_ADD across different TTS pool instances or speaker turns:
            // separate TextToSpeech instances would speak simultaneously, and
            // speaker transitions need a brief conversational breath pause onDone.
            if (i > startIndex &&
                (candidate.voiceId != anchorVoice || candidate.speakerKey != anchorSpeaker)
            ) {
                break
            }
            val utteranceId = ++nextUtteranceId
            utteranceChunks[utteranceId] = i
            val flush = flushFirst && i == startIndex
            if (!engine.speak(candidate.text, utteranceId, flush, candidate.voiceId)) {
                utteranceChunks.remove(utteranceId)
                if (i == current) {
                    MiruLog.w("tts", "event=tts_speak_failed chunk=$i")
                    // Chunks already queued before the failure must stop too.
                    clearSleepTimer()
                    invalidateUtterances()
                    engine.stop()
                    setState(
                        _state.value.copy(
                            status = TtsStatus.Failed,
                            message = "TTS speak failed",
                        ),
                    )
                    active = false
                    persist(wasPlaying = false, immediate = true)
                    return false
                }
                MiruLog.d("tts", "event=tts_lookahead_deferred chunk=$i current=$current")
                return true
            }
            queuedUpTo = i
        }
        return true
    }

    private fun topUpQueue(fromIndex: Int) {
        if (!active || !ready || chunks.isEmpty()) return
        val currentChunk = chunks.getOrNull(fromIndex) ?: return
        val targetEnd = minOf(fromIndex + LOOKAHEAD_CHUNKS - 1, chunks.lastIndex)
        if (queuedUpTo < targetEnd) {
            val start = maxOf(fromIndex, queuedUpTo + 1)
            if (start <= targetEnd) {
                val startChunk = chunks[start]
                if (startChunk.voiceId == currentChunk.voiceId &&
                    startChunk.speakerKey == currentChunk.speakerKey
                ) {
                    enqueueRange(start, targetEnd, flushFirst = false)
                }
            }
        }
    }

    // Status/chunk transitions only; never the spoken text.
    private fun setState(next: TtsState) {
        val previous = _state.value
        _state.value = next
        if (previous.status != next.status || previous.currentChunk != next.currentChunk) {
            MiruLog.event("tts", "state", "status" to next.status, "chunk" to next.currentChunk)
        }
    }

    private fun chunkState(index: Int, status: TtsStatus): TtsState {
        val chunk = chunks.getOrNull(index) ?: return TtsState(status = status)
        val totalSeconds = ttsEstimatedSeconds(chunkCharSuffix.getOrElse(0) { 0 }, speed)
        val remainingSeconds = ttsEstimatedSeconds(
            chunkCharSuffix.getOrElse(index) { 0 },
            speed,
        )
        return TtsState(
            status = status,
            currentChunk = index,
            chunkCount = chunks.size,
            blockId = if (summaryPlayback) null else chunk.blockId,
            sentenceIndex = chunk.sentenceIndex,
            // Do not paint the whole sentence before the platform reports its
            // first word range; that looked like a full-sentence flash.
            rangeStart = chunk.startOffset,
            rangeEnd = if (status == TtsStatus.Playing || status == TtsStatus.Loading) {
                chunk.startOffset
            } else {
                chunk.endOffset
            },
            translated = chunk.translated,
            isSummary = summaryPlayback,
            atEnd = index >= chunks.lastIndex,
            estimatedTotalSeconds = totalSeconds,
            estimatedRemainingSeconds = remainingSeconds,
            speakerName = chunk.speakerName,
        )
    }

    private fun rebuildChunkCharStats() {
        chunkCharSuffix = IntArray(chunks.size + 1)
        for (index in chunks.indices.reversed()) {
            chunkCharSuffix[index] = chunkCharSuffix[index + 1] + chunks[index].text.length
        }
    }

    /** Speed is live; a changed rate must not leave the old estimate behind. */
    private fun refreshTimeEstimate() {
        if (chunks.isEmpty()) return
        val total = ttsEstimatedSeconds(chunkCharSuffix.getOrElse(0) { 0 }, speed)
        val remaining = ttsEstimatedSeconds(chunkCharSuffix.getOrElse(current) { 0 }, speed)
        val state = _state.value
        if (state.estimatedTotalSeconds == total &&
            state.estimatedRemainingSeconds == remaining
        ) {
            return
        }
        setState(
            state.copy(
                estimatedTotalSeconds = total,
                estimatedRemainingSeconds = remaining,
            ),
        )
    }

    private fun stopInternal(keepStatus: Boolean) {
        pausedByFocusLoss = false
        active = false
        invalidateUtterances()
        engine.stop()
        if (!keepStatus) setState(TtsState())
    }

    private fun spokenSnapshot(spoken: Map<Int, String>): Map<Int, String> =
        if (spoken.isEmpty()) emptyMap() else spoken.toMap()

    private fun invalidateUtterances() {
        speakerSwitchJob?.cancel()
        speakerSwitchJob = null
        utteranceChunks.clear()
        queuedUpTo = -1
    }

    private fun onEngineReady() {
        ready = true
        applyPlaybackSettings()
        publishCapabilities()
        pending?.invoke()
        pending = null
    }

    private fun applySavedSettings(translated: Boolean = false) {
        appliedVoiceSlot = translated
        val saved = settingsStore.load().sanitized()
        _settings.value = saved
        val selection = sessionVoiceSelection(saved, translated)
        voiceId = selection.voiceId
        speed = saved.speed
        pitch = saved.pitch
        applyEngine(selection.engineId)
        applyPlaybackSettings()
        publishCapabilities()
    }

    /**
     * The text a session speaks. An Original session never reads the
     * translation; a Translation session rejects an incomplete chapter.
     */
    private fun sessionTranslations(
        language: TtsLanguage,
        translations: Map<Int, String>,
    ): Map<Int, String> {
        if (language == TtsLanguage.Original) return emptyMap()
        if (translations.isEmpty()) {
            MiruLog.event("tts", "text-fallback", "reason" to "translation-missing")
        }
        return translations
    }

    /**
     * The voice slot a session speaks with. A translated session without a
     * translated voice falls back to the original one; the fallback is logged
     * so a wrong language is visible in the diagnostics.
     */
    private fun sessionVoiceSelection(
        settings: TtsSettings,
        translated: Boolean,
    ): TtsVoiceSelection {
        val sanitized = settings.sanitized()
        val selection = sanitized.voiceForSession(translated)
        if (translated && sanitized.translatedVoiceId == null) {
            MiruLog.event("tts", "voice-fallback", "reason" to "translated-voice-unset")
        }
        return selection
    }

    /** Re-reads the durable TTS prefs after a backup restore. */
    fun reloadSettings() {
        // Restore runs on an IO thread; the controller and engine are main-confined.
        scope.launch {
            // The session prefs were written directly by the backup store.
            sessions.invalidate()
            val saved = settingsStore.load().sanitized()
            val selection = saved.voiceForSession(sessionTranslated)
            val targetEngine = selection.engineId ?: engine.defaultEngineId
            if (active && targetEngine != null && targetEngine != engine.currentEngineId) {
                // The engine restarts and its queue dies with it: the session
                // must re-queue the current chunk instead of staying "Playing"
                // without sound.
                invalidateUtterances()
                engine.stop()
                setState(chunkState(current, TtsStatus.Loading))
                pending = { speakFrom(current) }
            }
            applySavedSettings(translated = sessionTranslated)
        }
    }

    /** Auditions a voice without changing the selected voice/engine. */
    fun previewVoice(
        voiceId: String?,
        engineId: String?,
        speed: Float,
        pitch: Float,
        text: String,
        onUnavailable: () -> Unit = {},
    ) {
        if (active) pauseFromSystem()
        voicePreviewer.preview(voiceId, engineId, speed, pitch, text, onUnavailable)
    }

    fun stopVoicePreview() = voicePreviewer.stop()

    /** Returns true when the platform engine is being re-initialized. */
    private fun applyEngine(id: String?): Boolean {
        val target = id ?: engine.defaultEngineId
        if (target != null && target != engine.currentEngineId) {
            ready = false
            engine.selectEngine(target)
            return true
        }
        return false
    }

    private fun applyPlaybackSettings() {
        if (!ready) return
        speed = clampTtsSpeed(speed)
        pitch = clampTtsPitch(pitch)
        engine.setRate(speed)
        engine.setPitch(pitch)
        if (!engine.setVoice(voiceId)) {
            // A saved engine voice may be gone after an engine switch.
            MiruLog.event("tts", "voice-fallback", "reason" to "voice-unavailable")
            voiceId = null
            engine.setVoice(null)
        }
    }

    private fun publishCapabilities() {
        _capabilities.value = TtsCapabilities(
            ready = ready,
            // Auxiliary engine scans can still provide a usable catalog while
            // the selected engine is down; the picker must offer another
            // engine instead of a dead "unavailable" wall.
            voices = engine.voices,
            engines = engine.engines,
            currentEngineId = engine.currentEngineId,
            defaultEngineId = engine.defaultEngineId,
        )
    }

    private fun persist(
        wasPlaying: Boolean,
        immediate: Boolean = false,
        background: Boolean = false,
    ) {
        if (summaryPlayback) return
        val chunk = chunks.getOrNull(current) ?: return
        if (bookUrl.isBlank()) return
        sessions.save(
            TtsSession(
                bookUrl = bookUrl,
                chapterIndex = chapterIndex,
                chapterUrl = chunk.blockId.chapterUrl,
                blockIndex = chunk.blockId.index,
                sentenceIndex = chunk.sentenceIndex,
                charOffset = chunk.startOffset,
                voiceId = voiceId,
                speed = speed,
                pitch = pitch,
                wasPlaying = wasPlaying,
                translated = sessionTranslated,
                textHash = "${chunk.text.length}:${chunk.text.hashCode()}",
                updatedAt = System.currentTimeMillis(),
            ),
            immediate,
            background,
        )
    }

    private val listener = object : TtsEngineListener {
        override fun onReady(ok: Boolean) {
            if (ok) {
                onEngineReady()
            } else {
                active = false
                setState(TtsState(status = TtsStatus.Failed, message = "TTS unavailable"))
                pending = null
            }
        }

        override fun onVoicesChanged() {
            publishCapabilities()
        }

        override fun onStart(utteranceId: Int) {
            // Only utterances queued by the current speakFrom call are known;
            // a stopped/replaced queue no longer has any valid ids.
            val index = utteranceChunks[utteranceId] ?: return
            if (!active || index < current) return
            if (index > current || _state.value.status != TtsStatus.Playing) {
                current = index
                setState(chunkState(index, TtsStatus.Playing))
                persist(wasPlaying = true, immediate = true, background = true)
            }
            topUpQueue(index)
        }

        override fun onDone(utteranceId: Int) {
            val index = utteranceChunks.remove(utteranceId) ?: return
            if (!active || index < current) return
            if (index < chunks.lastIndex) {
                val nextIndex = index + 1
                if (queuedUpTo <= index) {
                    val prevChunk = chunks[index]
                    val nextChunk = chunks[nextIndex]
                    val speakerChanged = prevChunk.voiceId != nextChunk.voiceId ||
                        prevChunk.speakerKey != nextChunk.speakerKey
                    MiruLog.d("tts", "event=tts_queue_reprime next=$nextIndex total=${chunks.size} switch=$speakerChanged")
                    current = nextIndex
                    setState(chunkState(nextIndex, TtsStatus.Playing))
                    persist(wasPlaying = true, immediate = true, background = true)
                    warmUpcomingVoices(nextIndex)
                    val end = minOf(nextIndex + LOOKAHEAD_CHUNKS - 1, chunks.lastIndex)
                    if (speakerChanged && speakerSwitchPauseMs > 0L) {
                        speakerSwitchJob?.cancel()
                        speakerSwitchJob = scope.launch {
                            delay(speakerSwitchPauseMs)
                            if (!active || !ready || current != nextIndex) return@launch
                            enqueueRange(nextIndex, end, flushFirst = true)
                        }
                    } else {
                        enqueueRange(nextIndex, end, flushFirst = true)
                    }
                } else {
                    if (nextIndex > current) {
                        current = nextIndex
                        setState(chunkState(nextIndex, TtsStatus.Playing))
                        persist(wasPlaying = true, immediate = true, background = true)
                    }
                    topUpQueue(nextIndex)
                }
                return
            }
            current = index
            active = false
            persist(wasPlaying = false, immediate = true)
            if (summaryPlayback) {
                clearSleepTimer()
                setState(
                    _state.value.copy(
                        status = TtsStatus.Idle,
                        isSummary = true,
                        atEnd = true,
                        estimatedRemainingSeconds = 0,
                    ),
                )
                return
            }
            val timer = _sleepTimer.value
            if (timer?.mode == TtsSleepTimerMode.Chapters) {
                val left = timer.chaptersRemaining - 1
                if (left <= 0) {
                    clearSleepTimer()
                    invalidateUtterances()
                    setState(
                        _state.value.copy(
                            status = TtsStatus.Idle,
                            atEnd = true,
                            estimatedRemainingSeconds = 0,
                        ),
                    )
                    return
                }
                // The chapter timer continues chapters on its own, even when
                // auto-next is off: that is what "stop after N chapters" means.
                _sleepTimer.value = timer.copy(chaptersRemaining = left)
                chapterEndedNaturally = true
                setState(
                    _state.value.copy(
                        status = TtsStatus.Loading,
                        atEnd = true,
                        estimatedRemainingSeconds = 0,
                    ),
                )
                requestHandoff(TtsChapterDirection.Next)
                return
            }
            if (_settings.value.autoNextChapter) {
                // Keep the status active across the chapter load so the
                // foreground service is not torn down between chapters.
                chapterEndedNaturally = true
                setState(
                    _state.value.copy(
                        status = TtsStatus.Loading,
                        atEnd = true,
                        estimatedRemainingSeconds = 0,
                    ),
                )
                requestHandoff(TtsChapterDirection.Next)
            } else {
                // Playback ends here; a running minutes timer has nothing left
                // to stop and would only fire into an idle session.
                clearSleepTimer()
                setState(
                    _state.value.copy(
                        status = TtsStatus.Idle,
                        atEnd = true,
                        estimatedRemainingSeconds = 0,
                    ),
                )
            }
        }

        override fun onError(utteranceId: Int?) {
            // Late errors from a stopped/skipped queue must not fail this one.
            if (utteranceId != null && utteranceChunks.remove(utteranceId) == null) return
            if (utteranceId == null && !active) return
            handoffPending = false
            handoffTimeout?.cancel()
            handoffTimeout = null
            clearSleepTimer()
            invalidateUtterances()
            engine.stop()
            setState(_state.value.copy(status = TtsStatus.Failed, message = "TTS error"))
            active = false
            persist(wasPlaying = false, immediate = true)
        }

        override fun onRangeStart(utteranceId: Int, start: Int, end: Int) {
            val index = utteranceChunks[utteranceId] ?: return
            val state = _state.value
            // Late callbacks from a paused/skipped/replaced queue are not in
            // the map (or no longer match the live chunk); never move the
            // highlight for them.
            if (!active || index != current || state.currentChunk != index) return
            val chunk = chunks.getOrNull(index) ?: return
            if (state.blockId != chunk.blockId) return
            val base = chunk.startOffset
            val consumed = start.coerceIn(0, chunk.text.length)
            val remainingChars = (chunkCharSuffix.getOrElse(index) { 0 } - consumed)
                .coerceAtLeast(0)
            setState(
                state.copy(
                    rangeStart = base + start,
                    rangeEnd = base + end,
                    estimatedRemainingSeconds = ttsEstimatedSeconds(remainingChars, speed),
                ),
            )
        }
    }

    init {
        engine.listener = listener
        publishCapabilities()
        if (engine.isReady) onEngineReady()
    }
}

/**
 * First chunk at or after the reader's visible block. Chunks are ordered by
 * block, so a heading/image without speech is skipped rather than failing.
 * [charOffset] only matters when the anchor points inside a spoken block.
 */
internal fun ttsStartIndex(
    chunks: List<TtsChunk>,
    blockIndex: Int,
    charOffset: Int,
): Int {
    if (chunks.isEmpty()) return 0
    if (charOffset > 0) {
        chunks.indexOfFirst { chunk ->
            chunk.blockId.index == blockIndex &&
                charOffset >= chunk.startOffset &&
                charOffset < chunk.endOffset
        }.takeIf { it >= 0 }?.let { return it }
    }
    return chunks.indexOfFirst { it.blockId.index >= blockIndex }
        .takeIf { it >= 0 }
        ?: chunks.lastIndex
}

/** A chapter hand-off that never arrives must not hold Loading forever. */
private const val HandoffTimeoutMs = 610_000L
private const val LOOKAHEAD_CHUNKS = 4
private const val DEFAULT_SPEAKER_SWITCH_PAUSE_MS = 160L
