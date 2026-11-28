package dev.mirutime.app.features.memory.data

import android.content.Context
import dev.mirutime.app.di.TranslationGraph
import dev.mirutime.app.features.reader.document.BlockKind
import dev.mirutime.app.features.reader.document.ReaderDocument
import dev.mirutime.data.library.ChapterAudioScriptEntity
import dev.mirutime.data.library.LibraryRepository
import dev.mirutime.data.library.NovelAliasAddition
import dev.mirutime.data.library.NovelCharacterCandidate
import dev.mirutime.data.library.NovelCharacterEntity
import dev.mirutime.data.library.NovelCharacterStateEntity
import dev.mirutime.data.library.NovelEventCandidate
import dev.mirutime.data.library.NovelEventEntity
import dev.mirutime.data.library.NovelMemoryCodec
import dev.mirutime.data.library.NovelMemoryDeltaInput
import dev.mirutime.data.library.NovelMemoryMergeGuard
import dev.mirutime.data.library.NovelRelationCandidate
import dev.mirutime.data.library.NovelRelationEntity
import dev.mirutime.data.library.NovelStateCandidate
import dev.mirutime.data.library.NovelWorldNoteCandidate
import dev.mirutime.data.library.NovelWorldNoteEntity
import dev.mirutime.translator.director.AUDIO_DIRECTOR_SCHEMA_VERSION
import dev.mirutime.translator.director.ActiveCharacterBrief
import dev.mirutime.translator.director.ActiveEventBrief
import dev.mirutime.translator.director.ActivePromptContextBuilder
import dev.mirutime.translator.director.ActiveWorldNoteBrief
import dev.mirutime.translator.director.AudioDirectorJson
import dev.mirutime.translator.director.DialogueCandidateTagger
import dev.mirutime.translator.director.DirectorConfidence
import dev.mirutime.translator.director.DirectorDialogueAssignment
import dev.mirutime.translator.director.DirectorInputBlock
import dev.mirutime.translator.director.DirectorMemoryDelta
import dev.mirutime.translator.director.DirectorSceneSegment
import dev.mirutime.translator.director.PreviousSceneBrief
import dev.mirutime.feature.tts.TtsChapterVoicePlan
import dev.mirutime.feature.tts.TtsDialogueSpan
import dev.mirutime.feature.tts.TtsVoice
import dev.mirutime.feature.tts.eligibleCharacterVoices
import dev.mirutime.feature.tts.resolveCharacterVoiceId
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * Book-global Novel Memory snapshot (the primary model for a novel's characters,
 * relationships, storyline events, and world notes). Optional [filterUpToChapter]
 * lets the reader hide future spoilers beyond their current reading progress.
 */
data class BookNovelMemoryState(
    val bookId: Long? = null,
    val bookTitle: String = "",
    val totalChapters: Int = 0,
    val currentProgressChapter: Int? = null,
    val filterUpToChapter: Int? = null,
    val analyzedChapterCount: Int = 0,
    val characters: List<NovelCharacterEntity> = emptyList(),
    val statesByCharacterId: Map<String, NovelCharacterStateEntity> = emptyMap(),
    val relations: List<NovelRelationEntity> = emptyList(),
    val events: List<NovelEventEntity> = emptyList(),
    val worldNotes: List<NovelWorldNoteEntity> = emptyList(),
) {
    fun displayNameFor(rawId: String): String =
        formatCharacterDisplayName(rawId, characters)
}

/**
 * Lightweight chapter-level context shown in the Reader's quick bottom sheet
 * without leaving the page.
 */
data class ReaderChapterMemoryContext(
    val bookId: Long? = null,
    val chapterIndex: Int = 1,
    val totalBookCharacters: Int = 0,
    val analyzedChapterCount: Int = 0,
    val hasChapterAnalysis: Boolean = false,
    val currentScene: DirectorSceneSegment? = null,
    val allScenes: List<DirectorSceneSegment> = emptyList(),
    val chapterCharacters: List<NovelCharacterEntity> = emptyList(),
    val allCharacters: List<NovelCharacterEntity> = emptyList(),
    val statesByCharacterId: Map<String, NovelCharacterStateEntity> = emptyMap(),
) {
    fun displayNameFor(rawId: String): String =
        formatCharacterDisplayName(rawId, allCharacters)
}

internal fun formatCharacterDisplayName(
    rawId: String,
    characters: List<NovelCharacterEntity>,
): String {
    val cleaned = rawId.trim()
    characters.firstOrNull { it.characterId == cleaned }?.let { return it.canonicalName }
    val normalized = NovelMemoryMergeGuard.normalizeKey(cleaned)
    if (normalized.isNotEmpty()) {
        characters.firstOrNull {
            it.characterId == normalized ||
                NovelMemoryMergeGuard.normalizeKey(it.canonicalName) == normalized
        }?.let { return it.canonicalName }
    }
    if (cleaned.startsWith("unresolved:", ignoreCase = true) ||
        cleaned.startsWith("npc:", ignoreCase = true)
    ) {
        return when (cleaned.substringAfter(':').lowercase()) {
            "male_deep" -> "Người lạ (giọng nam trầm)"
            "male_young" -> "Người lạ (nam trẻ)"
            "female_soft" -> "Người lạ (giọng nữ nhẹ)"
            "female_sharp" -> "Người lạ (giọng nữ sắc)"
            "elder" -> "Lão giả chưa rõ tên"
            else -> "Người chưa rõ tên"
        }
    }
    return cleaned.replace('_', ' ')
}

class NovelMemoryService(
    context: Context,
    private val repository: LibraryRepository,
    private val translationGraph: TranslationGraph,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _enabledBooks = MutableStateFlow(loadEnabledSet())
    val enabledBooks: StateFlow<Set<String>> = _enabledBooks.asStateFlow()

    private val _voiceDisabledBooks = MutableStateFlow(loadVoiceDisabledSet())
    val voiceDisabledBooks: StateFlow<Set<String>> = _voiceDisabledBooks.asStateFlow()

    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    private fun loadEnabledSet(): Set<String> =
        prefs.getStringSet(KEY_ENABLED_BOOKS, emptySet())?.toSet().orEmpty()

    private fun loadVoiceDisabledSet(): Set<String> =
        prefs.getStringSet(KEY_VOICE_DISABLED_BOOKS, emptySet())?.toSet().orEmpty()

    fun isAutoMemoryEnabled(bookUrl: String): Boolean =
        bookUrl.isNotBlank() && bookUrl in _enabledBooks.value

    fun setAutoMemoryEnabled(bookUrl: String, enabled: Boolean) {
        if (bookUrl.isBlank()) return
        _enabledBooks.update { current ->
            val next = if (enabled) current + bookUrl else current - bookUrl
            prefs.edit().putStringSet(KEY_ENABLED_BOOKS, next).apply()
            next
        }
        _revision.update { it + 1 }
    }

    /** Character Voice TTS is ON by default unless the user explicitly disables it for [bookUrl]. */
    fun isCharacterVoiceEnabled(bookUrl: String): Boolean =
        bookUrl.isNotBlank() && bookUrl !in _voiceDisabledBooks.value

    fun setCharacterVoiceEnabled(bookUrl: String, enabled: Boolean) {
        if (bookUrl.isBlank()) return
        _voiceDisabledBooks.update { current ->
            val next = if (enabled) current - bookUrl else current + bookUrl
            prefs.edit().putStringSet(KEY_VOICE_DISABLED_BOOKS, next).apply()
            next
        }
        _revision.update { it + 1 }
    }

    private fun bumpRevision() {
        _revision.update { it + 1 }
    }

    /** Quick summary count for BookScreen's tool tile badge. */
    suspend fun characterCountForBook(bookUrl: String): Int = withContext(Dispatchers.IO) {
        val book = repository.book(bookUrl) ?: return@withContext 0
        repository.novelCharacters(book.bookId, includeMerged = false).size
    }

    /** Loads the book-global Novel Memory (optionally capped at [filterUpToChapter] for spoiler safety). */
    suspend fun loadBookMemory(
        bookUrl: String,
        filterUpToChapter: Int?,
    ): BookNovelMemoryState = withContext(Dispatchers.IO) {
        val book = repository.book(bookUrl) ?: return@withContext BookNovelMemoryState()
        val chapters = repository.chapters(book.bookId)
        val progress = repository.progress(book.bookId)
        val progressChapterIdx = progress?.chapterId?.let { cid ->
            chapters.firstOrNull { it.chapterId == cid }?.idx
        } ?: book.lastChapterIndex ?: chapters.filter { it.read }.maxOfOrNull { it.idx }

        val cap = filterUpToChapter ?: Int.MAX_VALUE
        val allChars = repository.novelCharacters(book.bookId, includeMerged = false)
            .filter { it.firstSeenChapter <= cap }
            .sortedWith(
                compareBy<NovelCharacterEntity> {
                    when (it.roleTier) {
                        "MAIN" -> 0
                        "SUPPORTING" -> 1
                        else -> 2
                    }
                }.thenByDescending { it.lastSeenChapter }.thenBy { it.canonicalName },
            )
        val states = repository.novelCharacterStatesUpTo(book.bookId, cap)
            .associateBy { it.characterId }
        val relations = repository.novelRelationsUpTo(book.bookId, cap)
        val events = repository.novelEventsUpTo(book.bookId, cap, limit = 120)
        val worldNotes = repository.novelWorldNotesUpTo(book.bookId, cap)
        val analyzedCount = repository.scriptedChapterIdsForBook(book.bookId).size

        BookNovelMemoryState(
            bookId = book.bookId,
            bookTitle = book.title,
            totalChapters = chapters.size.coerceAtLeast(book.totalChapters),
            currentProgressChapter = progressChapterIdx,
            filterUpToChapter = filterUpToChapter,
            analyzedChapterCount = analyzedCount,
            characters = allChars,
            statesByCharacterId = states,
            relations = relations,
            events = events,
            worldNotes = worldNotes,
        )
    }

    /** Loads quick scene + active character context for the Reader's bottom sheet. */
    suspend fun loadReaderContext(
        bookUrl: String,
        chapterIndex: Int,
        chapterUrl: String,
        activeBlockIndex: Int,
    ): ReaderChapterMemoryContext = withContext(Dispatchers.IO) {
        val book = repository.book(bookUrl)
            ?: return@withContext ReaderChapterMemoryContext(chapterIndex = chapterIndex)
        val chapters = repository.chapters(book.bookId)
        val chapter = chapters.firstOrNull { it.url == chapterUrl }
            ?: chapters.firstOrNull { it.idx == chapterIndex }
        val script = chapter?.let { repository.chapterAudioScript(it.chapterId) }
        val scenes = script?.let { AudioDirectorJson.decodeScenes(it.scenesJson) }.orEmpty()
        val currentScene = scenes.firstOrNull { activeBlockIndex in it.startBlock..it.endBlock }
            ?: scenes.lastOrNull { it.startBlock <= activeBlockIndex }
            ?: scenes.firstOrNull()

        val allChars = repository.novelCharacters(book.bookId, includeMerged = false)
            .filter { it.firstSeenChapter <= chapterIndex }
        val states = repository.novelCharacterStatesUpTo(book.bookId, chapterIndex)
            .associateBy { it.characterId }
        val presentIds = scenes.flatMap { it.present }.toSet()
        val chapterChars = allChars.filter {
            it.characterId in presentIds ||
                (it.firstSeenChapter <= chapterIndex && it.lastSeenChapter >= chapterIndex)
        }.ifEmpty { allChars.take(6) }
        val analyzedCount = repository.scriptedChapterIdsForBook(book.bookId).size

        ReaderChapterMemoryContext(
            bookId = book.bookId,
            chapterIndex = chapterIndex,
            totalBookCharacters = allChars.size,
            analyzedChapterCount = analyzedCount,
            hasChapterAnalysis = script != null,
            currentScene = currentScene,
            allScenes = scenes,
            chapterCharacters = chapterChars,
            allCharacters = allChars,
            statesByCharacterId = states,
        )
    }

    suspend fun analyzeChapter(
        bookUrl: String,
        chapterIndex: Int,
        chapterUrl: String,
        document: ReaderDocument,
        translations: Map<Int, String>?,
        targetLanguage: String,
        force: Boolean = false,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val inputBlocks = extractDirectorBlocks(document, translations)
        if (inputBlocks.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Chapter is empty"))
        }
        val book = repository.book(bookUrl)
            ?: return@withContext Result.failure(IllegalStateException("Book is not saved in database yet"))
        val chapters = repository.chapters(book.bookId)
        val chapter = chapters.firstOrNull { it.url == chapterUrl }
            ?: chapters.firstOrNull { it.idx == chapterIndex }
            ?: return@withContext Result.failure(IllegalStateException("Chapter is not indexed yet"))

        val sourceHash = hashBlocks(inputBlocks)
        if (!force) {
            val cached = repository.chapterAudioScript(chapter.chapterId)
            if (cached != null &&
                cached.sourceHash == sourceHash &&
                cached.schemaVersion == AUDIO_DIRECTOR_SCHEMA_VERSION
            ) {
                return@withContext Result.success(Unit)
            }
        }

        val prevChapter = chapters
            .filter { it.idx < chapterIndex }
            .maxByOrNull { it.idx }
        val prevScene = prevChapter
            ?.let { repository.chapterAudioScript(it.chapterId) }
            ?.let { AudioDirectorJson.decodeScenes(it.scenesJson).lastOrNull() }
            ?.let { last ->
                PreviousSceneBrief(
                    chapterIndex = prevChapter.idx,
                    location = last.location,
                    presentIds = last.present,
                    situation = last.situation,
                )
            }

        val activeCharacters = repository.novelCharacters(book.bookId, includeMerged = false)
        val statesMap = repository.novelCharacterStatesUpTo(book.bookId, chapterIndex)
            .associateBy { it.characterId }
        val relationsUpTo = repository.novelRelationsUpTo(book.bookId, chapterIndex)
        val charNameById = activeCharacters.associate { it.characterId to it.canonicalName }

        val characterBriefs = activeCharacters.map { ch ->
            val st = statesMap[ch.characterId]
            val stateParts = listOfNotNull(
                st?.affiliation?.takeIf { it.isNotBlank() },
                st?.location?.takeIf { it.isNotBlank() }?.let { "@$it" },
                st?.status?.takeIf { it.isNotBlank() },
            ).joinToString(", ")
            val relParts = relationsUpTo
                .filter { it.fromId == ch.characterId || it.toId == ch.characterId }
                .take(2)
                .joinToString("; ") { rel ->
                    val otherId = if (rel.fromId == ch.characterId) rel.toId else rel.fromId
                    val otherName = charNameById[otherId] ?: otherId
                    "${rel.relationLabel} với $otherName"
                }
            ActiveCharacterBrief(
                characterId = ch.characterId,
                canonicalName = ch.canonicalName,
                aliases = NovelMemoryCodec.decodeStringList(ch.aliasesJson),
                gender = ch.gender,
                roleTier = ch.roleTier,
                lastSeenChapter = ch.lastSeenChapter,
                stateSummary = stateParts,
                relationSummary = relParts,
            )
        }

        val eventBriefs = repository.novelEventsUpTo(book.bookId, chapterIndex, limit = 16)
            .map { ActiveEventBrief(it.chapterIndex, it.kind, it.summary) }
        val noteBriefs = repository.novelWorldNotesUpTo(book.bookId, chapterIndex)
            .map { ActiveWorldNoteBrief(it.noteId, it.category, it.name, it.summary) }

        val joinedText = inputBlocks.joinToString("\n") { it.text }
        val activeContext = ActivePromptContextBuilder.build(
            chapterIndex = chapterIndex,
            chapterText = joinedText,
            previousScene = prevScene,
            allCharacters = characterBriefs,
            recentEvents = eventBriefs,
            worldNotes = noteBriefs,
        )

        val analysis = translationGraph.analyzeChapterForMemory(
            chapterIndex = chapterIndex,
            blocks = inputBlocks,
            activeContext = activeContext,
            targetLanguage = targetLanguage,
        )
        val output = analysis.getOrElse { return@withContext Result.failure(it) }

        val timestamp = now()
        val deltaInput = output.memoryDelta.toDeltaInput()
        val placeholderScript = ChapterAudioScriptEntity(
            chapterId = chapter.chapterId,
            sourceHash = sourceHash,
            schemaVersion = AUDIO_DIRECTOR_SCHEMA_VERSION,
            scenesJson = "[]",
            dialoguesJson = "[]",
            updatedAt = timestamp,
        )

        repository.applyChapterDirectorAnalysis(
            bookId = book.bookId,
            chapterIndex = chapterIndex,
            now = timestamp,
            script = placeholderScript,
            delta = deltaInput,
        ) { resolvedIds ->
            fun mapSpeaker(raw: String): String {
                val trimmed = raw.trim()
                if (NovelMemoryMergeGuard.isEphemeralSpeaker(trimmed)) return trimmed
                return resolvedIds[trimmed]
                    ?: resolvedIds[NovelMemoryMergeGuard.normalizeKey(trimmed)]
                    ?: trimmed
            }
            val rewrittenScenes = output.scenes.map { sc ->
                sc.copy(present = sc.present.map(::mapSpeaker).distinct())
            }
            val rewrittenDialogues = output.dialogues.map { dg ->
                dg.copy(
                    speaker = mapSpeaker(dg.speaker),
                    to = dg.to?.let(::mapSpeaker),
                )
            }
            placeholderScript.copy(
                scenesJson = AudioDirectorJson.encodeScenes(rewrittenScenes),
                dialoguesJson = AudioDirectorJson.encodeDialogues(rewrittenDialogues),
            )
        }
        bumpRevision()
        Result.success(Unit)
    }

    suspend fun saveUserCharacterEdits(
        bookId: Long,
        character: NovelCharacterEntity,
        effectiveChapterIndex: Int,
        affiliation: String,
        location: String,
        status: String,
        goal: String,
        locked: Boolean = true,
    ) = withContext(Dispatchers.IO) {
        val ts = now()
        repository.saveNovelCharacter(
            character.copy(
                lockedByUser = locked,
                updatedAt = ts,
            ),
        )
        if (affiliation.isNotBlank() || location.isNotBlank() || status.isNotBlank() || goal.isNotBlank()) {
            repository.saveNovelCharacterState(
                NovelCharacterStateEntity(
                    bookId = bookId,
                    characterId = character.characterId,
                    effectiveFromChapter = effectiveChapterIndex.coerceAtLeast(1),
                    affiliation = affiliation.trim(),
                    location = location.trim(),
                    status = status.trim(),
                    goal = goal.trim(),
                    basis = "EXPLICIT",
                    confidence = "HIGH",
                    lockedByUser = locked,
                    updatedAt = ts,
                ),
            )
        }
        bumpRevision()
    }

    suspend fun toggleCharacterLock(bookId: Long, characterId: String, locked: Boolean) =
        withContext(Dispatchers.IO) {
            val current = repository.novelCharacter(bookId, characterId) ?: return@withContext
            repository.saveNovelCharacter(current.copy(lockedByUser = locked, updatedAt = now()))
            bumpRevision()
        }

    suspend fun saveCharacterVoice(
        bookId: Long,
        characterId: String,
        userVoiceId: String?,
        voiceDisabled: Boolean,
    ) = withContext(Dispatchers.IO) {
        val current = repository.novelCharacter(bookId, characterId) ?: return@withContext
        repository.saveNovelCharacter(
            current.copy(
                userVoiceId = userVoiceId?.trim()?.takeIf { it.isNotEmpty() },
                voiceDisabled = voiceDisabled,
                lockedByUser = true,
                updatedAt = now(),
            ),
        )
        bumpRevision()
    }

    /**
     * Builds the exact character-offset dialogue voice map for [document] from
     * saved `chapter_audio_scripts` + global `novel_characters`.
     * - Inner thoughts (`THOUGHT`), skill names (`NON_DIALOGUE`), and low-confidence
     *   guesses stay on the Narrator voice (`null`).
     * - Spoken dialogue (`SPOKEN`) resolves through the book's global character table.
     */
    suspend fun buildChapterVoicePlan(
        bookUrl: String,
        document: ReaderDocument,
        translations: Map<Int, String>?,
        translated: Boolean,
        narratorVoiceId: String?,
        engineId: String?,
        installedVoices: List<TtsVoice>,
        localeLanguage: String,
    ): TtsChapterVoicePlan = withContext(Dispatchers.IO) {
        if (document.chapterUrl.isBlank() || !isCharacterVoiceEnabled(bookUrl)) {
            return@withContext TtsChapterVoicePlan(document.chapterUrl)
        }
        val book = repository.book(bookUrl)
            ?: return@withContext TtsChapterVoicePlan(document.chapterUrl)
        val chapters = repository.chapters(book.bookId)
        val chapter = chapters.firstOrNull { it.url == document.chapterUrl }
            ?: chapters.firstOrNull { it.idx == document.chapterIndex }
            ?: return@withContext TtsChapterVoicePlan(document.chapterUrl)
        val script = repository.chapterAudioScript(chapter.chapterId)
            ?: return@withContext TtsChapterVoicePlan(document.chapterUrl)
        val dialogues = AudioDirectorJson.decodeDialogues(script.dialoguesJson)
        dev.mirutime.core.log.MiruLog.d("memory", "event=voice_plan_input chapter=${document.chapterIndex} url=${document.chapterUrl} dialogues=${dialogues.size} scriptUpdated=${script.updatedAt}")
        if (dialogues.isEmpty()) {
            return@withContext TtsChapterVoicePlan(document.chapterUrl)
        }

        val inputBlocks = extractDirectorBlocks(
            document = document,
            translations = if (translated) translations else null,
        )
        if (inputBlocks.isEmpty()) {
            return@withContext TtsChapterVoicePlan(document.chapterUrl)
        }
        val tagged = DialogueCandidateTagger.tagBlocks(inputBlocks)
        if (tagged.candidates.isEmpty()) {
            return@withContext TtsChapterVoicePlan(document.chapterUrl)
        }

        val characters = repository.novelCharacters(book.bookId, includeMerged = false)
        val byId = characters.associateBy { it.characterId }
        val byNormalized = characters.associateBy { NovelMemoryMergeGuard.normalizeKey(it.canonicalName) }
        val eligible = eligibleCharacterVoices(installedVoices, engineId, localeLanguage)
        val installedIds = installedVoices.mapTo(HashSet()) { it.id }
        val dialogueByQuoteId = dialogues.associateBy { it.q }

        val spansByBlock = LinkedHashMap<Int, MutableList<TtsDialogueSpan>>()
        for (cand in tagged.candidates) {
            val dg = dialogueByQuoteId[cand.quoteId] ?: continue
            if (dg.confidence == DirectorConfidence.LOW) continue
            val rawSpeaker = dg.speaker.trim()
            if (rawSpeaker.isEmpty() || rawSpeaker.equals("narrator", ignoreCase = true)) continue

            val matchedChar = byId[rawSpeaker]
                ?: byId[NovelMemoryMergeGuard.normalizeKey(rawSpeaker)]
                ?: byNormalized[NovelMemoryMergeGuard.normalizeKey(rawSpeaker)]

            val resolvedVoiceId = if (matchedChar != null) {
                resolveCharacterVoiceId(
                    characterId = matchedChar.characterId,
                    gender = matchedChar.gender,
                    voiceProfile = matchedChar.voiceProfile,
                    userVoiceId = matchedChar.userVoiceId,
                    voiceDisabled = matchedChar.voiceDisabled,
                    narratorVoiceId = narratorVoiceId,
                    eligibleVoices = eligible,
                    allInstalledVoiceIds = installedIds,
                )
            } else if (NovelMemoryMergeGuard.isEphemeralSpeaker(rawSpeaker)) {
                val archetype = rawSpeaker.substringAfter(':').lowercase()
                val ephemGender = when {
                    archetype.startsWith("female") -> "FEMALE"
                    archetype.startsWith("male") || archetype == "elder" -> "MALE"
                    else -> "UNKNOWN"
                }
                resolveCharacterVoiceId(
                    characterId = rawSpeaker,
                    gender = ephemGender,
                    voiceProfile = archetype,
                    userVoiceId = null,
                    voiceDisabled = false,
                    narratorVoiceId = narratorVoiceId,
                    eligibleVoices = eligible,
                    allInstalledVoiceIds = installedIds,
                )
            } else {
                null
            }

            if (!resolvedVoiceId.isNullOrBlank()) {
                val speakerLabel = matchedChar?.canonicalName ?: formatCharacterDisplayName(rawSpeaker, characters)
                spansByBlock.getOrPut(cand.blockIndex) { ArrayList() } += TtsDialogueSpan(
                    startOffset = cand.startOffset,
                    endOffset = cand.endOffset,
                    voiceId = resolvedVoiceId,
                    speakerKey = matchedChar?.characterId ?: rawSpeaker,
                    speakerName = speakerLabel,
                )
            }
        }
        val plan = TtsChapterVoicePlan(
            chapterUrl = document.chapterUrl,
            spansByBlock = spansByBlock,
        )
        dev.mirutime.core.log.MiruLog.d("memory", "event=voice_plan_output chapter=${document.chapterIndex} candidates=${tagged.candidates.size} matched=${spansByBlock.values.sumOf { it.size }} voices=${spansByBlock.values.flatten().map { it.voiceId }.distinct().joinToString(",")}")
        plan
    }

    suspend fun mergeCharacters(bookId: Long, sourceId: String, targetId: String): Boolean =
        withContext(Dispatchers.IO) {
            val ok = repository.mergeNovelCharacters(bookId, sourceId, targetId, now())
            if (ok) bumpRevision()
            ok
        }

    suspend fun deleteCharacter(bookId: Long, characterId: String) =
        withContext(Dispatchers.IO) {
            repository.deleteNovelCharacter(bookId, characterId)
            bumpRevision()
        }

    suspend fun saveUserRelation(
        bookId: Long,
        fromId: String,
        toId: String,
        effectiveFromChapter: Int,
        label: String,
        locked: Boolean = true,
    ) = withContext(Dispatchers.IO) {
        if (fromId == toId || label.isBlank()) return@withContext
        repository.saveNovelRelation(
            NovelRelationEntity(
                bookId = bookId,
                fromId = fromId,
                toId = toId,
                effectiveFromChapter = effectiveFromChapter.coerceAtLeast(1),
                relationLabel = label.trim(),
                basis = "EXPLICIT",
                confidence = "HIGH",
                lockedByUser = locked,
                updatedAt = now(),
            ),
        )
        bumpRevision()
    }

    suspend fun deleteRelation(
        bookId: Long,
        fromId: String,
        toId: String,
        effectiveFromChapter: Int,
    ) = withContext(Dispatchers.IO) {
        repository.deleteNovelRelation(bookId, fromId, toId, effectiveFromChapter)
        bumpRevision()
    }

    suspend fun deleteEvent(id: Long) = withContext(Dispatchers.IO) {
        repository.deleteNovelEvent(id)
        bumpRevision()
    }

    suspend fun deleteWorldNote(bookId: Long, noteId: String, effectiveFromChapter: Int) =
        withContext(Dispatchers.IO) {
            repository.deleteNovelWorldNote(bookId, noteId, effectiveFromChapter)
            bumpRevision()
        }

    companion object {
        private const val PREFS_NAME = "miru_novel_memory_prefs"
        private const val KEY_ENABLED_BOOKS = "enabled_books"
        private const val KEY_VOICE_DISABLED_BOOKS = "voice_disabled_books"

        fun extractDirectorBlocks(
            document: ReaderDocument,
            translations: Map<Int, String>?,
        ): List<DirectorInputBlock> = document.blocks
            .filter { it.kind == BlockKind.Heading || it.kind == BlockKind.Paragraph }
            .mapNotNull { block ->
                val text = (translations?.get(block.id.index)?.trim()?.takeIf { it.isNotEmpty() }
                    ?: block.original.trim())
                if (text.isEmpty()) null else DirectorInputBlock(block.id.index, text)
            }

        private fun hashBlocks(blocks: List<DirectorInputBlock>): String {
            val digest = MessageDigest.getInstance("SHA-256")
            for (b in blocks) {
                digest.update("${b.index}:${b.text}\n".toByteArray(Charsets.UTF_8))
            }
            return digest.digest().take(12).joinToString("") { "%02x".format(it) }
        }
    }
}

private fun DirectorMemoryDelta.toDeltaInput(): NovelMemoryDeltaInput = NovelMemoryDeltaInput(
    newCharacters = newCharacters.map {
        NovelCharacterCandidate(
            proposedId = it.id,
            name = it.name,
            aliases = it.aliases,
            gender = it.gender,
            roleTier = it.tier,
            voiceProfile = it.voice,
            traits = it.traits,
            confidence = it.confidence.name,
            basis = it.basis.name,
        )
    },
    aliasAdditions = aliasAdditions.map {
        NovelAliasAddition(
            characterId = it.id,
            aliases = it.aliases,
            confidence = it.confidence.name,
        )
    },
    states = states.map {
        NovelStateCandidate(
            characterId = it.id,
            affiliation = it.affiliation,
            location = it.location,
            status = it.status,
            goal = it.goal,
            confidence = it.confidence.name,
            basis = it.basis.name,
        )
    },
    relations = relations.map {
        NovelRelationCandidate(
            fromId = it.from,
            toId = it.to,
            relationLabel = it.label,
            confidence = it.confidence.name,
            basis = it.basis.name,
        )
    },
    events = events.map {
        NovelEventCandidate(
            kind = it.kind,
            summary = it.summary,
            involvedIds = it.involved,
            confidence = it.confidence.name,
            basis = it.basis.name,
        )
    },
    worldNotes = worldNotes.map {
        NovelWorldNoteCandidate(
            noteId = it.id,
            category = it.category,
            name = it.name,
            summary = it.summary,
            confidence = it.confidence.name,
            basis = it.basis.name,
        )
    },
)
