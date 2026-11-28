package dev.mirutime.app.features.memory.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.mirutime.app.R
import dev.mirutime.app.features.memory.data.BookNovelMemoryState
import dev.mirutime.app.features.memory.data.NovelMemoryService
import dev.mirutime.app.features.memory.data.ReaderChapterMemoryContext
import dev.mirutime.app.shell.LocalImeBottom
import dev.mirutime.data.library.NovelCharacterEntity
import dev.mirutime.data.library.NovelCharacterStateEntity
import dev.mirutime.data.library.NovelMemoryCodec
import dev.mirutime.feature.reader.api.ReaderMemorySheetArgs
import dev.mirutime.feature.reader.api.ReaderTranslationStatus
import dev.mirutime.uikit.AppBottomSheet
import dev.mirutime.uikit.LocalMiruExtraColors
import dev.mirutime.uikit.MiruButton
import dev.mirutime.uikit.MiruButtonStyle
import dev.mirutime.uikit.MiruCard
import dev.mirutime.uikit.MiruCardType
import dev.mirutime.uikit.MiruChipFlow
import dev.mirutime.uikit.MiruFilterChip
import dev.mirutime.uikit.MiruRowDivider
import dev.mirutime.uikit.MiruSearchBar
import dev.mirutime.uikit.MiruSize
import dev.mirutime.uikit.MiruSpace
import dev.mirutime.uikit.MiruTextField
import dev.mirutime.uikit.SettingsPage
import dev.mirutime.uikit.SettingsSwitchRow
import dev.mirutime.uikit.SheetHeaderAction
import dev.mirutime.uikit.SheetSection
import kotlinx.coroutines.launch

private enum class MemorySection {
    Characters,
    Relations,
    Storyline,
}

/**
 * Book-global Novel Memory screen opened from BookScreen ("Công cụ sách -> Trí nhớ truyện")
 * or from the Reader's quick Memory sheet ("Xem toàn bộ").
 */
@Composable
fun NovelMemoryScreen(
    bookUrl: String,
    contentPadding: PaddingValues,
    service: NovelMemoryService,
) {
    val scope = rememberCoroutineScope()
    val extra = LocalMiruExtraColors.current
    val enabledBooks by service.enabledBooks.collectAsState()
    val revision by service.revision.collectAsState()
    val autoEnabled = bookUrl in enabledBooks

    var hideFutureSpoilers by rememberSaveable(bookUrl) { mutableStateOf(true) }
    var section by rememberSaveable(bookUrl) { mutableStateOf(MemorySection.Characters) }
    var searchQuery by rememberSaveable(bookUrl) { mutableStateOf("") }
    var state by remember(bookUrl) { mutableStateOf(BookNovelMemoryState()) }
    var hasDataBeyondProgress by remember(bookUrl) { mutableStateOf(false) }

    var editingCharacter by remember { mutableStateOf<NovelCharacterEntity?>(null) }
    var mergingCharacter by remember { mutableStateOf<NovelCharacterEntity?>(null) }
    var deletingCharacter by remember { mutableStateOf<NovelCharacterEntity?>(null) }
    var addingRelation by remember { mutableStateOf(false) }

    LaunchedEffect(bookUrl, revision, hideFutureSpoilers) {
        if (bookUrl.isBlank()) return@LaunchedEffect
        val unfiltered = service.loadBookMemory(bookUrl, filterUpToChapter = null)
        val prog = unfiltered.currentProgressChapter
        hasDataBeyondProgress = prog != null && (
            unfiltered.characters.any { it.firstSeenChapter > prog } ||
                unfiltered.events.any { it.chapterIndex > prog } ||
                unfiltered.relations.any { it.effectiveFromChapter > prog }
            )
        state = if (hideFutureSpoilers && prog != null) {
            service.loadBookMemory(bookUrl, filterUpToChapter = prog)
        } else {
            unfiltered
        }
    }

    val filteredCharacters = remember(state.characters, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) {
            state.characters
        } else {
            state.characters.filter { ch ->
                ch.canonicalName.lowercase().contains(q) ||
                    NovelMemoryCodec.decodeStringList(ch.aliasesJson)
                        .any { it.lowercase().contains(q) } ||
                    ch.traits.lowercase().contains(q)
            }
        }
    }

    val hasAnyMemory = state.analyzedChapterCount > 0 ||
        state.characters.isNotEmpty() ||
        state.relations.isNotEmpty() ||
        state.events.isNotEmpty() ||
        state.worldNotes.isNotEmpty()

    SettingsPage(
        contentPadding = contentPadding,
        bottomInset = LocalImeBottom.current + MiruSize.ButtonCompact,
    ) {
        item(key = "overview") {
            MiruCard(contentPadding = PaddingValues(0.dp)) {
                SettingsSwitchRow(
                    title = "Tự động ghi nhớ khi đọc",
                    subtitle = "Tự cập nhật nhân vật, mối quan hệ và diễn biến ngầm khi bạn mở đọc chương mới",
                    checked = autoEnabled,
                    onChange = { service.setAutoMemoryEnabled(bookUrl, it) },
                )
                MiruRowDivider()
                Column(
                    modifier = Modifier.padding(horizontal = MiruSpace.L, vertical = MiruSpace.M),
                    verticalArrangement = Arrangement.spacedBy(MiruSpace.S),
                ) {
                    if (!hasAnyMemory) {
                        Text(
                            text = "Chưa có dữ liệu ghi nhớ cho bộ truyện này.",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Bật Tự động ghi nhớ ở trên rồi mở đọc bất kỳ chương nào. Ứng dụng sẽ tự động tổng hợp hồ sơ nhân vật, tên gọi khác, quan hệ và diễn biến xuyên suốt bộ truyện.",
                            style = MaterialTheme.typography.bodySmall,
                            color = extra.muted,
                        )
                    } else {
                        Text(
                            text = "Đã ghi nhớ từ ${state.analyzedChapterCount} chương · " +
                                "${state.characters.size} nhân vật · ${state.relations.size} mối quan hệ",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        val prog = state.currentProgressChapter
                        if (prog != null && (hasDataBeyondProgress || hideFutureSpoilers)) {
                            MiruChipFlow {
                                MiruFilterChip(
                                    selected = hideFutureSpoilers,
                                    onClick = { hideFutureSpoilers = true },
                                    label = "Đến chương đang đọc (≤ Chương $prog)",
                                )
                                MiruFilterChip(
                                    selected = !hideFutureSpoilers,
                                    onClick = { hideFutureSpoilers = false },
                                    label = "Toàn bộ đã ghi nhận",
                                )
                            }
                        }
                    }
                }
            }
        }

        if (hasAnyMemory) {
            item(key = "sections") {
                MiruChipFlow {
                    MiruFilterChip(
                        selected = section == MemorySection.Characters,
                        onClick = { section = MemorySection.Characters },
                        label = "Nhân vật (${state.characters.size})",
                    )
                    MiruFilterChip(
                        selected = section == MemorySection.Relations,
                        onClick = { section = MemorySection.Relations },
                        label = "Mối quan hệ (${state.relations.size})",
                    )
                    MiruFilterChip(
                        selected = section == MemorySection.Storyline,
                        onClick = { section = MemorySection.Storyline },
                        label = "Diễn biến (${state.events.size + state.worldNotes.size})",
                    )
                }
            }

            when (section) {
                MemorySection.Characters -> {
                    if (state.characters.size >= 4) {
                        item(key = "char-search") {
                            MiruSearchBar(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = "Tìm tên nhân vật hoặc tên gọi khác…",
                            )
                        }
                    }
                    if (filteredCharacters.isEmpty()) {
                        item(key = "char-empty") {
                            MiruCard {
                                Text(
                                    text = if (searchQuery.isNotBlank()) {
                                        "Không tìm thấy nhân vật phù hợp với “$searchQuery”."
                                    } else {
                                        "Chưa có nhân vật nào được ghi nhận đến mốc chương hiện tại."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = extra.muted,
                                )
                            }
                        }
                    } else {
                        items(filteredCharacters, key = { "char_${it.characterId}" }) { ch ->
                            val st = state.statesByCharacterId[ch.characterId]
                            CharacterMemoryCard(
                                character = ch,
                                currentState = st,
                                canMerge = state.characters.size >= 2,
                                onEdit = { editingCharacter = ch },
                                onMerge = { mergingCharacter = ch },
                                onToggleLock = {
                                    val bookId = state.bookId ?: return@CharacterMemoryCard
                                    scope.launch {
                                        service.toggleCharacterLock(bookId, ch.characterId, !ch.lockedByUser)
                                    }
                                },
                                onDelete = { deletingCharacter = ch },
                            )
                        }
                    }
                }

                MemorySection.Relations -> {
                    if (state.characters.size >= 2) {
                        item(key = "rel-add") {
                            MiruChipFlow {
                                MiruFilterChip(
                                    selected = false,
                                    onClick = { addingRelation = true },
                                    label = "+ Thêm mối quan hệ",
                                )
                            }
                        }
                    }
                    if (state.relations.isEmpty()) {
                        item(key = "rel-empty") {
                            MiruCard {
                                Text(
                                    text = "Chưa có mối quan hệ nào được ghi nhận.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = extra.muted,
                                )
                            }
                        }
                    } else {
                        items(
                            state.relations,
                            key = { "rel_${it.fromId}_${it.toId}_${it.effectiveFromChapter}" },
                        ) { rel ->
                            MiruCard {
                                Text(
                                    text = "${state.displayNameFor(rel.fromId)} → ${state.displayNameFor(rel.toId)}",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(Modifier.height(MiruSpace.Xxs))
                                Text(
                                    text = rel.relationLabel,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(Modifier.height(MiruSpace.Xs))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    val meta = buildList {
                                        add("Từ Chương ${rel.effectiveFromChapter}")
                                        if (rel.basis == "INFERRED") add("Suy luận")
                                        if (rel.lockedByUser) add("Đã khóa")
                                    }.joinToString(" · ")
                                    Text(
                                        text = meta,
                                        style = MiruCardType.Meta,
                                        color = extra.muted,
                                        modifier = Modifier.weight(1f),
                                    )
                                    MiruFilterChip(
                                        selected = false,
                                        onClick = {
                                            val bookId = state.bookId ?: return@MiruFilterChip
                                            scope.launch {
                                                service.deleteRelation(
                                                    bookId = bookId,
                                                    fromId = rel.fromId,
                                                    toId = rel.toId,
                                                    effectiveFromChapter = rel.effectiveFromChapter,
                                                )
                                            }
                                        },
                                        label = "Xóa",
                                    )
                                }
                            }
                        }
                    }
                }

                MemorySection.Storyline -> {
                    val chronologicalEvents = state.events.sortedWith(
                        compareBy<dev.mirutime.data.library.NovelEventEntity> { it.chapterIndex }
                            .thenBy { it.id },
                    )
                    if (chronologicalEvents.isEmpty() && state.worldNotes.isEmpty()) {
                        item(key = "story-empty") {
                            MiruCard {
                                Text(
                                    text = "Chưa có sự kiện hay bối cảnh quan trọng nào được ghi nhận.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = extra.muted,
                                )
                            }
                        }
                    }
                    items(chronologicalEvents, key = { "ev_${it.id}" }) { ev ->
                        val involvedNames = NovelMemoryCodec.decodeStringList(ev.involvedIdsJson)
                            .map { state.displayNameFor(it) }
                            .distinct()
                        MiruCard {
                            Text(
                                text = "Chương ${ev.chapterIndex} · ${humanEventKind(ev.kind)}",
                                style = MiruCardType.Meta,
                                fontWeight = FontWeight.SemiBold,
                                color = extra.accent,
                            )
                            Spacer(Modifier.height(MiruSpace.Xxs))
                            Text(
                                text = ev.summary,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            if (involvedNames.isNotEmpty()) {
                                Spacer(Modifier.height(MiruSpace.Xs))
                                Text(
                                    text = "Nhân vật liên quan: ${involvedNames.joinToString(", ")}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = extra.muted,
                                )
                            }
                            Spacer(Modifier.height(MiruSpace.Xs))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                MiruFilterChip(
                                    selected = false,
                                    onClick = { scope.launch { service.deleteEvent(ev.id) } },
                                    label = "Xóa",
                                )
                            }
                        }
                    }

                    if (state.worldNotes.isNotEmpty()) {
                        item(key = "world-header") {
                            Text(
                                text = "BỐI CẢNH & CHI TIẾT QUAN TRỌNG",
                                style = MaterialTheme.typography.labelSmall,
                                color = extra.muted,
                                modifier = Modifier.padding(top = MiruSpace.S),
                            )
                        }
                        items(
                            state.worldNotes,
                            key = { "note_${it.noteId}_${it.effectiveFromChapter}" },
                        ) { note ->
                            MiruCard {
                                Text(
                                    text = "${humanWorldCategory(note.category)} · Chương ${note.effectiveFromChapter}",
                                    style = MiruCardType.Meta,
                                    color = extra.accent,
                                )
                                Spacer(Modifier.height(MiruSpace.Xxs))
                                Text(
                                    text = note.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(Modifier.height(MiruSpace.Xxs))
                                Text(
                                    text = note.summary,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(Modifier.height(MiruSpace.Xs))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    MiruFilterChip(
                                        selected = false,
                                        onClick = {
                                            val bookId = state.bookId ?: return@MiruFilterChip
                                            scope.launch {
                                                service.deleteWorldNote(
                                                    bookId = bookId,
                                                    noteId = note.noteId,
                                                    effectiveFromChapter = note.effectiveFromChapter,
                                                )
                                            }
                                        },
                                        label = "Xóa",
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val editTarget = editingCharacter
    val bookId = state.bookId
    if (editTarget != null && bookId != null) {
        EditCharacterSheet(
            character = editTarget,
            currentState = state.statesByCharacterId[editTarget.characterId],
            defaultChapter = state.currentProgressChapter ?: editTarget.lastSeenChapter.coerceAtLeast(1),
            onDismiss = { editingCharacter = null },
            onSave = { updatedChar, aff, loc, status, goal ->
                scope.launch {
                    service.saveUserCharacterEdits(
                        bookId = bookId,
                        character = updatedChar,
                        effectiveChapterIndex = state.currentProgressChapter
                            ?: updatedChar.lastSeenChapter.coerceAtLeast(1),
                        affiliation = aff,
                        location = loc,
                        status = status,
                        goal = goal,
                        locked = true,
                    )
                    editingCharacter = null
                }
            },
        )
    }

    val mergeSource = mergingCharacter
    if (mergeSource != null && bookId != null) {
        val candidates = state.characters.filter { it.characterId != mergeSource.characterId }
        MergeCharacterSheet(
            source = mergeSource,
            candidates = candidates,
            onDismiss = { mergingCharacter = null },
            onConfirm = { targetId ->
                scope.launch {
                    service.mergeCharacters(bookId, mergeSource.characterId, targetId)
                    mergingCharacter = null
                }
            },
        )
    }

    val deleteTarget = deletingCharacter
    if (deleteTarget != null && bookId != null) {
        AppBottomSheet(
            title = "Xóa nhân vật?",
            description = "Hồ sơ của “${deleteTarget.canonicalName}” và các trạng thái liên quan sẽ bị xóa khỏi Trí nhớ truyện.",
            onClose = { deletingCharacter = null },
            closeLabel = "Hủy",
            doneLabel = "Xóa",
            doneDanger = true,
            onDone = {
                scope.launch {
                    service.deleteCharacter(bookId, deleteTarget.characterId)
                    deletingCharacter = null
                }
            },
            content = {},
        )
    }

    if (addingRelation && bookId != null && state.characters.size >= 2) {
        AddRelationSheet(
            characters = state.characters,
            onDismiss = { addingRelation = false },
            onSave = { fromId, toId, label ->
                scope.launch {
                    service.saveUserRelation(
                        bookId = bookId,
                        fromId = fromId,
                        toId = toId,
                        effectiveFromChapter = state.currentProgressChapter ?: 1,
                        label = label,
                        locked = true,
                    )
                    addingRelation = false
                }
            },
        )
    }
}

/**
 * Quick contextual Memory bottom sheet inside ReaderScreen: shows what is happening
 * in the current scene, which characters are present, and links to the full book memory.
 */
@Composable
fun ReaderMemorySheet(
    bookUrl: String,
    args: ReaderMemorySheetArgs,
    targetLanguage: String,
    service: NovelMemoryService,
    onOpenFullMemory: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val extra = LocalMiruExtraColors.current
    val enabledBooks by service.enabledBooks.collectAsState()
    val revision by service.revision.collectAsState()
    val autoEnabled = bookUrl in enabledBooks

    var ctx by remember(bookUrl, args.document.chapterUrl) {
        mutableStateOf(ReaderChapterMemoryContext(chapterIndex = args.document.chapterIndex))
    }
    var analyzing by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(
        bookUrl,
        args.document.chapterIndex,
        args.document.chapterUrl,
        args.activeBlockIndex,
        revision,
    ) {
        ctx = service.loadReaderContext(
            bookUrl = bookUrl,
            chapterIndex = args.document.chapterIndex,
            chapterUrl = args.document.chapterUrl,
            activeBlockIndex = args.activeBlockIndex,
        )
    }

    fun triggerAnalyze(force: Boolean, useOriginal: Boolean = false) {
        if (analyzing) return
        analyzing = true
        errorMessage = null
        scope.launch {
            val trans = if (useOriginal || !args.translationEnabled) null else args.translations
            val result = service.analyzeChapter(
                bookUrl = bookUrl,
                chapterIndex = args.document.chapterIndex,
                chapterUrl = args.document.chapterUrl,
                document = args.document,
                translations = trans,
                targetLanguage = targetLanguage,
                force = force,
            )
            result.onFailure { err ->
                errorMessage = err.message ?: "Không thể phân tích chương này. Kiểm tra lại cài đặt API Gemini."
            }
            analyzing = false
        }
    }

    val translationStillRunning = args.translationEnabled &&
        args.translationStatus == ReaderTranslationStatus.Loading &&
        args.translations.isNullOrEmpty()

    AppBottomSheet(
        title = stringResource(R.string.tool_memory),
        description = "Chương ${args.document.chapterIndex} · Bối cảnh & nhân vật hiện tại",
        onClose = args.onDismiss,
        headerAction = {
            SheetHeaderAction(
                label = if (ctx.totalBookCharacters > 0) {
                    "Toàn bộ (${ctx.totalBookCharacters})"
                } else {
                    "Toàn bộ"
                },
                onClick = {
                    args.onDismiss()
                    onOpenFullMemory()
                },
            )
        },
    ) {
        SettingsSwitchRow(
            title = "Tự động ghi nhớ bộ truyện này",
            subtitle = "Tự cập nhật ngầm nhân vật và mạch truyện khi đọc sang chương mới",
            checked = autoEnabled,
            onChange = { enabled ->
                service.setAutoMemoryEnabled(bookUrl, enabled)
                if (enabled && !ctx.hasChapterAnalysis && !analyzing && !translationStillRunning) {
                    triggerAnalyze(force = false)
                }
            },
            horizontalPadding = 0.dp,
        )

        SheetSection(
            title = "Bối cảnh đoạn đang đọc",
            initiallyExpanded = true,
        ) {
            Column(
                modifier = Modifier.padding(bottom = MiruSpace.S),
                verticalArrangement = Arrangement.spacedBy(MiruSpace.S),
            ) {
                val scene = ctx.currentScene
                if (analyzing) {
                    MiruButton(
                        onClick = {},
                        enabled = false,
                        busy = true,
                        style = MiruButtonStyle.Secondary,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Đang ghi nhớ Chương ${args.document.chapterIndex}…")
                    }
                } else if (scene != null) {
                    MiruCard {
                        if (scene.location.isNotBlank()) {
                            Text(
                                text = "Địa điểm: ${scene.location}",
                                style = MiruCardType.Meta,
                                fontWeight = FontWeight.SemiBold,
                                color = extra.accent,
                            )
                            Spacer(Modifier.height(MiruSpace.Xxs))
                        }
                        if (scene.situation.isNotBlank()) {
                            Text(
                                text = scene.situation,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        if (scene.present.isNotEmpty()) {
                            val names = scene.present.map { ctx.displayNameFor(it) }.distinct()
                            Spacer(Modifier.height(MiruSpace.Xs))
                            Text(
                                text = "Đang có mặt: ${names.joinToString(", ")}",
                                style = MaterialTheme.typography.bodySmall,
                                color = extra.muted,
                            )
                        }
                        if (!scene.subtext.isNullOrBlank()) {
                            Spacer(Modifier.height(MiruSpace.Xs))
                            Text(
                                text = "Ẩn ý: ${scene.subtext}",
                                style = MaterialTheme.typography.bodySmall,
                                fontStyle = FontStyle.Italic,
                                color = extra.muted,
                            )
                        }
                    }
                    MiruButton(
                        onClick = { triggerAnalyze(force = true) },
                        style = MiruButtonStyle.Secondary,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Phân tích lại chương này")
                    }
                } else if (translationStillRunning) {
                    Text(
                        text = "Đang chờ dịch xong chương này để tự động ghi nhớ bằng tiếng Việt.",
                        style = MaterialTheme.typography.bodySmall,
                        color = extra.muted,
                    )
                    MiruButton(
                        onClick = { triggerAnalyze(force = true, useOriginal = true) },
                        style = MiruButtonStyle.Secondary,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Ghi nhớ ngay từ bản gốc")
                    }
                } else {
                    Text(
                        text = "Chương này chưa được ghi nhớ vào bộ truyện.",
                        style = MaterialTheme.typography.bodySmall,
                        color = extra.muted,
                    )
                    MiruButton(
                        onClick = { triggerAnalyze(force = true) },
                        style = MiruButtonStyle.Primary,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Ghi nhớ chương này ngay")
                    }
                }

                if (errorMessage != null) {
                    Text(
                        text = errorMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }

        SheetSection(
            title = "Nhân vật xuất hiện (${ctx.chapterCharacters.size})",
            initiallyExpanded = true,
        ) {
            Column(
                modifier = Modifier.padding(bottom = MiruSpace.S),
                verticalArrangement = Arrangement.spacedBy(MiruSpace.S),
            ) {
                if (ctx.chapterCharacters.isEmpty()) {
                    Text(
                        text = "Chưa có nhân vật nào được ghi nhận ở chương này.",
                        style = MaterialTheme.typography.bodySmall,
                        color = extra.muted,
                    )
                } else {
                    ctx.chapterCharacters.forEach { ch ->
                        val aliases = NovelMemoryCodec.decodeStringList(ch.aliasesJson)
                        val st = ctx.statesByCharacterId[ch.characterId]
                        val stateLine = formatStateSummary(st)
                        MiruCard {
                            Text(
                                text = ch.canonicalName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            val meta = humanCharacterShortMeta(ch)
                            if (meta.isNotEmpty()) {
                                Text(
                                    text = meta,
                                    style = MiruCardType.Meta,
                                    color = extra.muted,
                                )
                            }
                            if (aliases.isNotEmpty()) {
                                Spacer(Modifier.height(MiruSpace.Xxs))
                                Text(
                                    text = "Tên khác: ${aliases.joinToString(", ")}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = extra.muted,
                                )
                            }
                            val summaryLine = stateLine.ifBlank { ch.traits.trim() }
                            if (summaryLine.isNotBlank()) {
                                Spacer(Modifier.height(MiruSpace.Xxs))
                                Text(
                                    text = summaryLine,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                }

                MiruButton(
                    onClick = {
                        args.onDismiss()
                        onOpenFullMemory()
                    },
                    style = MiruButtonStyle.Secondary,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Mở sổ tay Trí nhớ toàn bộ truyện")
                }
            }
        }
    }
}

@Composable
private fun CharacterMemoryCard(
    character: NovelCharacterEntity,
    currentState: NovelCharacterStateEntity?,
    canMerge: Boolean,
    onEdit: () -> Unit,
    onMerge: () -> Unit,
    onToggleLock: () -> Unit,
    onDelete: () -> Unit,
) {
    val extra = LocalMiruExtraColors.current
    val aliases = remember(character.aliasesJson) {
        NovelMemoryCodec.decodeStringList(character.aliasesJson)
    }
    val traitsText = character.traits.trim()
    val stateSummary = remember(currentState) { formatStateSummary(currentState) }

    MiruCard {
        Text(
            text = character.canonicalName,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        val meta = humanCharacterFullMeta(character)
        if (meta.isNotEmpty()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = meta,
                style = MiruCardType.Meta,
                color = if (character.lockedByUser) extra.accent else extra.muted,
            )
        }
        if (aliases.isNotEmpty()) {
            Spacer(Modifier.height(MiruSpace.Xs))
            Text(
                text = "Tên gọi khác: ${aliases.joinToString(", ")}",
                style = MaterialTheme.typography.bodySmall,
                color = extra.muted,
            )
        }
        if (traitsText.isNotEmpty()) {
            Spacer(Modifier.height(MiruSpace.Xxs))
            Text(
                text = "Đặc điểm: $traitsText",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        if (currentState != null && stateSummary.isNotBlank()) {
            Spacer(Modifier.height(MiruSpace.Xs))
            val suffix = if (currentState.basis == "INFERRED") " (suy luận)" else ""
            Text(
                text = "Hiện tại (Chương ${currentState.effectiveFromChapter}): $stateSummary$suffix",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Spacer(Modifier.height(MiruSpace.S))
        MiruChipFlow {
            MiruFilterChip(
                selected = false,
                onClick = onEdit,
                label = "Chỉnh sửa",
            )
            if (canMerge) {
                MiruFilterChip(
                    selected = false,
                    onClick = onMerge,
                    label = "Gộp trùng",
                )
            }
            MiruFilterChip(
                selected = character.lockedByUser,
                onClick = onToggleLock,
                label = if (character.lockedByUser) "Đã khóa" else "Khóa",
            )
            MiruFilterChip(
                selected = false,
                onClick = onDelete,
                label = "Xóa",
            )
        }
    }
}

@Composable
private fun EditCharacterSheet(
    character: NovelCharacterEntity,
    currentState: NovelCharacterStateEntity?,
    defaultChapter: Int,
    onDismiss: () -> Unit,
    onSave: (
        updated: NovelCharacterEntity,
        affiliation: String,
        location: String,
        status: String,
        goal: String,
    ) -> Unit,
) {
    var name by remember(character) { mutableStateOf(character.canonicalName) }
    var aliasesText by remember(character) {
        mutableStateOf(NovelMemoryCodec.decodeStringList(character.aliasesJson).joinToString(", "))
    }
    var gender by remember(character) { mutableStateOf(character.gender) }
    var roleTier by remember(character) { mutableStateOf(character.roleTier) }
    var traitsText by remember(character) { mutableStateOf(character.traits) }
    var affiliation by remember(currentState) { mutableStateOf(currentState?.affiliation.orEmpty()) }
    var location by remember(currentState) { mutableStateOf(currentState?.location.orEmpty()) }
    var status by remember(currentState) { mutableStateOf(currentState?.status.orEmpty()) }
    var goal by remember(currentState) { mutableStateOf(currentState?.goal.orEmpty()) }

    AppBottomSheet(
        title = "Chỉnh sửa nhân vật",
        description = "Thông tin bạn sửa sẽ được khóa lại để AI không tự ý ghi đè ở các chương sau",
        onClose = onDismiss,
        closeLabel = "Hủy",
        doneLabel = "Lưu",
        doneEnabled = name.isNotBlank(),
        onDone = {
            val aliases = aliasesText.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            onSave(
                character.copy(
                    canonicalName = name.trim(),
                    aliasesJson = NovelMemoryCodec.encodeStringList(aliases),
                    gender = gender,
                    roleTier = roleTier,
                    traits = traitsText.trim(),
                ),
                affiliation,
                location,
                status,
                goal,
            )
        },
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(MiruSpace.M),
            modifier = Modifier.padding(bottom = MiruSpace.S),
        ) {
            MiruTextField(
                value = name,
                onValueChange = { name = it },
                label = "Tên chính thức",
            )
            MiruTextField(
                value = aliasesText,
                onValueChange = { aliasesText = it },
                label = "Tên gọi khác / Biệt danh (cách nhau bằng dấu phẩy)",
            )
            Column(verticalArrangement = Arrangement.spacedBy(MiruSpace.Xs)) {
                Text(
                    text = "Giới tính",
                    style = MaterialTheme.typography.labelMedium,
                    color = LocalMiruExtraColors.current.muted,
                )
                MiruChipFlow {
                    listOf(
                        "FEMALE" to "Nữ",
                        "MALE" to "Nam",
                        "UNKNOWN" to "Chưa rõ",
                    ).forEach { (code, label) ->
                        MiruFilterChip(
                            selected = gender == code,
                            onClick = { gender = code },
                            label = label,
                        )
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(MiruSpace.Xs)) {
                Text(
                    text = "Vai trò trong truyện",
                    style = MaterialTheme.typography.labelMedium,
                    color = LocalMiruExtraColors.current.muted,
                )
                MiruChipFlow {
                    listOf(
                        "MAIN" to "Nhân vật chính",
                        "SUPPORTING" to "Nhân vật quan trọng",
                        "RECURRING" to "Nhân vật phụ",
                    ).forEach { (code, label) ->
                        MiruFilterChip(
                            selected = roleTier == code,
                            onClick = { roleTier = code },
                            label = label,
                        )
                    }
                }
            }
            MiruTextField(
                value = traitsText,
                onValueChange = { traitsText = it },
                label = "Tính cách / Đặc điểm nhận diện",
            )
            MiruTextField(
                value = affiliation,
                onValueChange = { affiliation = it },
                label = "Thân phận / Thế lực (từ Chương $defaultChapter)",
            )
            MiruTextField(
                value = location,
                onValueChange = { location = it },
                label = "Vị trí hiện tại",
            )
            MiruTextField(
                value = status,
                onValueChange = { status = it },
                label = "Tình trạng hiện tại",
            )
            MiruTextField(
                value = goal,
                onValueChange = { goal = it },
                label = "Mục tiêu hiện tại",
            )
        }
    }
}

@Composable
private fun MergeCharacterSheet(
    source: NovelCharacterEntity,
    candidates: List<NovelCharacterEntity>,
    onDismiss: () -> Unit,
    onConfirm: (targetId: String) -> Unit,
) {
    var selectedTargetId by remember(candidates) {
        mutableStateOf(candidates.firstOrNull()?.characterId.orEmpty())
    }
    AppBottomSheet(
        title = "Gộp nhân vật bị trùng",
        description = "Tên và các mối quan hệ của “${source.canonicalName}” sẽ được chuyển sang nhân vật bạn chọn bên dưới.",
        onClose = onDismiss,
        closeLabel = "Hủy",
        doneLabel = "Gộp ngay",
        doneEnabled = selectedTargetId.isNotBlank(),
        onDone = { onConfirm(selectedTargetId) },
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(MiruSpace.Xs),
            modifier = Modifier.padding(bottom = MiruSpace.S),
        ) {
            Text(
                text = "Chọn hồ sơ đích để giữ lại:",
                style = MaterialTheme.typography.labelMedium,
                color = LocalMiruExtraColors.current.muted,
            )
            MiruChipFlow {
                candidates.forEach { cand ->
                    MiruFilterChip(
                        selected = selectedTargetId == cand.characterId,
                        onClick = { selectedTargetId = cand.characterId },
                        label = cand.canonicalName,
                    )
                }
            }
        }
    }
}

@Composable
private fun AddRelationSheet(
    characters: List<NovelCharacterEntity>,
    onDismiss: () -> Unit,
    onSave: (fromId: String, toId: String, label: String) -> Unit,
) {
    var fromIdx by remember { mutableIntStateOf(0) }
    var toIdx by remember { mutableIntStateOf(if (characters.size > 1) 1 else 0) }
    var label by remember { mutableStateOf("") }

    AppBottomSheet(
        title = "Thêm mối quan hệ",
        description = "Ghi nhận mối quan hệ cố định giữa hai nhân vật trong truyện",
        onClose = onDismiss,
        closeLabel = "Hủy",
        doneLabel = "Lưu",
        doneEnabled = fromIdx != toIdx && label.isNotBlank(),
        onDone = {
            onSave(
                characters[fromIdx].characterId,
                characters[toIdx].characterId,
                label.trim(),
            )
        },
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(MiruSpace.M),
            modifier = Modifier.padding(bottom = MiruSpace.S),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(MiruSpace.Xs)) {
                Text(
                    text = "Nhân vật thứ nhất",
                    style = MaterialTheme.typography.labelMedium,
                    color = LocalMiruExtraColors.current.muted,
                )
                MiruChipFlow {
                    characters.forEachIndexed { idx, ch ->
                        MiruFilterChip(
                            selected = fromIdx == idx,
                            onClick = { fromIdx = idx },
                            label = ch.canonicalName,
                        )
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(MiruSpace.Xs)) {
                Text(
                    text = "Nhân vật thứ hai",
                    style = MaterialTheme.typography.labelMedium,
                    color = LocalMiruExtraColors.current.muted,
                )
                MiruChipFlow {
                    characters.forEachIndexed { idx, ch ->
                        MiruFilterChip(
                            selected = toIdx == idx,
                            onClick = { toIdx = idx },
                            label = ch.canonicalName,
                        )
                    }
                }
            }
            MiruTextField(
                value = label,
                onValueChange = { label = it },
                label = "Mối quan hệ (ví dụ: chị em cùng cha khác mẹ, sư đồ, kẻ thù…)",
            )
        }
    }
}

private fun humanGender(gender: String): String? = when (gender.uppercase()) {
    "FEMALE" -> "Nữ"
    "MALE" -> "Nam"
    else -> null
}

private fun humanRole(roleTier: String): String? = when (roleTier.uppercase()) {
    "MAIN" -> "Nhân vật chính"
    "SUPPORTING" -> "Nhân vật quan trọng"
    "RECURRING" -> "Nhân vật phụ"
    "MINOR" -> "Nhân vật thoáng qua"
    else -> null
}

private fun humanCharacterShortMeta(ch: NovelCharacterEntity): String =
    listOfNotNull(humanGender(ch.gender), humanRole(ch.roleTier)).joinToString(" · ")

private fun humanCharacterFullMeta(ch: NovelCharacterEntity): String = buildList {
    humanGender(ch.gender)?.let(::add)
    humanRole(ch.roleTier)?.let(::add)
    if (ch.firstSeenChapter == ch.lastSeenChapter) {
        add("Xuất hiện Chương ${ch.firstSeenChapter}")
    } else {
        add("Chương ${ch.firstSeenChapter}–${ch.lastSeenChapter}")
    }
    if (ch.lockedByUser) add("Đã khóa")
}.joinToString(" · ")

private fun formatStateSummary(st: NovelCharacterStateEntity?): String {
    if (st == null) return ""
    return buildList {
        st.affiliation.trim().takeIf { it.isNotEmpty() }?.let(::add)
        st.location.trim().takeIf { it.isNotEmpty() }?.let { add("đang ở $it") }
        st.status.trim().takeIf { it.isNotEmpty() }?.let(::add)
        st.goal.trim().takeIf { it.isNotEmpty() }?.let { add("mục tiêu: $it") }
    }.joinToString(" · ")
}

private fun humanEventKind(kind: String): String = when (kind.uppercase()) {
    "PLOT" -> "Diễn biến chính"
    "REVEAL" -> "Tiết lộ quan trọng"
    "CONFLICT" -> "Xung đột"
    "TURNING_POINT" -> "Bước ngoặt"
    "PROMISE" -> "Giao ước / Lời hứa"
    "RELATIONSHIP" -> "Chuyển biến quan hệ"
    else -> "Sự kiện"
}

private fun humanWorldCategory(category: String): String = when (category.uppercase()) {
    "LOCATION" -> "Địa điểm"
    "ITEM" -> "Vật phẩm"
    "FACTION" -> "Thế lực"
    "SKILL", "CULTIVATION" -> "Năng lực / Công pháp"
    else -> "Chi tiết bối cảnh"
}
