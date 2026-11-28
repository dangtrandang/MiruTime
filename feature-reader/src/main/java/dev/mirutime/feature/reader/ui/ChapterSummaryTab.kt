package dev.mirutime.feature.reader.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.mirutime.app.features.reader.document.BlockKind
import dev.mirutime.app.features.reader.document.ReaderDocument
import dev.mirutime.feature.reader.R
import dev.mirutime.feature.reader.api.ReaderChapterTranslation
import dev.mirutime.feature.reader.api.ReaderTranslationStatus
import dev.mirutime.feature.tts.TtsStatus

internal enum class ReaderChapterTab { Content, Summary }

internal sealed interface ChapterSummaryUiState {
    data object Idle : ChapterSummaryUiState
    data object WaitingForTranslation : ChapterSummaryUiState
    data object Summarizing : ChapterSummaryUiState
    data class Ready(val text: String) : ChapterSummaryUiState
    data class Failed(val message: String, val translationFailed: Boolean = false) : ChapterSummaryUiState
}

internal sealed interface SummarySourceResult {
    data class Ready(val text: String) : SummarySourceResult
    data object WaitingForTranslation : SummarySourceResult
    data object TranslationFailed : SummarySourceResult
    data object Empty : SummarySourceResult
}

internal fun summaryChapterText(
    document: ReaderDocument,
    translations: Map<Int, String>? = null,
): String = document.blocks
    .filter { it.kind == BlockKind.Heading || it.kind == BlockKind.Paragraph }
    .map { block ->
        val translated = translations?.get(block.id.index)?.trim()?.takeIf { it.isNotEmpty() }
        translated ?: block.original.trim()
    }
    .filter { it.isNotEmpty() }
    .joinToString("\n\n")

internal fun resolveSummarySource(
    document: ReaderDocument,
    translationEnabled: Boolean,
    translationEntry: ReaderChapterTranslation?,
    allowOriginalFallback: Boolean = false,
): SummarySourceResult {
    if (document.translationOnly || !translationEnabled || allowOriginalFallback) {
        val text = summaryChapterText(
            document = document,
            translations = if (document.translationOnly) null else translationEntry?.translations,
        )
        return if (text.isBlank()) SummarySourceResult.Empty else SummarySourceResult.Ready(text)
    }
    return when (translationEntry?.status) {
        null, ReaderTranslationStatus.Loading -> SummarySourceResult.WaitingForTranslation
        ReaderTranslationStatus.Failed -> SummarySourceResult.TranslationFailed
        ReaderTranslationStatus.Ready -> {
            val text = summaryChapterText(document, translationEntry.translations)
            if (text.isBlank()) SummarySourceResult.Empty else SummarySourceResult.Ready(text)
        }
    }
}

@Composable
internal fun ChapterSummaryTab(
    chapterTitle: String,
    summaryState: ChapterSummaryUiState,
    pageBackground: Color,
    textColor: Color,
    fontSizeSp: Float,
    lineHeightMultiplier: Float,
    ttsStatus: TtsStatus,
    isSummaryPlaying: Boolean,
    canNextChapter: Boolean,
    autoContinueSummary: Boolean,
    onAutoContinueSummaryChange: (Boolean) -> Unit,
    onNextChapterSummary: () -> Unit,
    onSelectContentTab: () -> Unit,
    onPlayOrToggleSummary: ((String) -> Unit)?,
    onRetry: () -> Unit,
    onSummarizeOriginal: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(pageBackground)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
        ) {
            IconButton(onClick = onSelectContentTab) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.rd_summary_tab_content),
                    tint = textColor,
                )
            }
            Text(
                text = chapterTitle.ifBlank { stringResource(R.string.rd_summary_tab_summary) },
                style = MaterialTheme.typography.titleMedium,
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (summaryState is ChapterSummaryUiState.Ready) {
                if (onPlayOrToggleSummary != null) {
                    val activeSummary = isSummaryPlaying &&
                        (ttsStatus == TtsStatus.Playing || ttsStatus == TtsStatus.Loading)
                    val pausedSummary = isSummaryPlaying && ttsStatus == TtsStatus.Paused
                    FilledTonalButton(
                        onClick = { onPlayOrToggleSummary(summaryState.text) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = when {
                                activeSummary -> Icons.Filled.Pause
                                pausedSummary -> Icons.Filled.PlayArrow
                                else -> Icons.Outlined.RecordVoiceOver
                            },
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(
                                when {
                                    activeSummary -> R.string.rd_summary_pause
                                    pausedSummary -> R.string.rd_summary_resume
                                    else -> R.string.rd_summary_play
                                },
                            ),
                        )
                    }
                }
                IconButton(onClick = onRetry) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = stringResource(R.string.rd_summary_regenerate),
                        tint = textColor,
                    )
                }
            }
        }
        PrimaryTabRow(
            selectedTabIndex = 1,
            containerColor = pageBackground,
            contentColor = textColor,
        ) {
            Tab(
                selected = false,
                onClick = onSelectContentTab,
                text = { Text(stringResource(R.string.rd_summary_tab_content), color = textColor.copy(alpha = 0.72f)) },
            )
            Tab(
                selected = true,
                onClick = {},
                text = { Text(stringResource(R.string.rd_summary_tab_summary), color = textColor) },
            )
        }
        HorizontalDivider(color = textColor.copy(alpha = 0.12f))
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            when (summaryState) {
                ChapterSummaryUiState.Idle,
                ChapterSummaryUiState.WaitingForTranslation,
                ChapterSummaryUiState.Summarizing -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                    ) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(16.dp))
                        Text(
                            text = stringResource(
                                if (summaryState == ChapterSummaryUiState.WaitingForTranslation) {
                                    R.string.rd_summary_waiting_translation
                                } else {
                                    R.string.rd_summary_loading
                                },
                            ),
                            color = textColor,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
                is ChapterSummaryUiState.Failed -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                    ) {
                        Text(
                            text = summaryState.message,
                            color = textColor,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Spacer(Modifier.height(16.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(onClick = onRetry) {
                                Text(stringResource(R.string.rd_summary_retry))
                            }
                            if (summaryState.translationFailed) {
                                OutlinedButton(onClick = onSummarizeOriginal) {
                                    Text(stringResource(R.string.rd_summary_use_original))
                                }
                            }
                        }
                    }
                }
                is ChapterSummaryUiState.Ready -> {
                    val scrollState = rememberScrollState()
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(scrollState)
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                    ) {
                        SelectionContainer {
                            Text(
                                text = summaryState.text,
                                color = textColor,
                                fontSize = fontSizeSp.sp,
                                lineHeight = (fontSizeSp * lineHeightMultiplier).sp,
                            )
                        }
                        if (canNextChapter) {
                            Spacer(Modifier.height(20.dp))
                            HorizontalDivider(color = textColor.copy(alpha = 0.12f))
                            Spacer(Modifier.height(12.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                FilledTonalButton(onClick = onNextChapterSummary) {
                                    Icon(
                                        imageVector = Icons.Filled.SkipNext,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.rd_summary_next_chapter))
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            FilterChip(
                                selected = autoContinueSummary,
                                onClick = { onAutoContinueSummaryChange(!autoContinueSummary) },
                                label = { Text(stringResource(R.string.rd_summary_auto_next)) },
                            )
                        }
                        Spacer(Modifier.height(64.dp))
                    }
                }
            }
        }
    }
}

// Only backend-owned, fixed messages may be exposed; arbitrary exceptions can contain secrets.
internal fun safeSummaryFailure(error: Throwable?): String = when (error?.message) {
    "Chapter is empty",
    "Gemini API key is not configured",
    "Gemini summary was truncated; try increasing the output limit",
    "Gemini blocked this summary",
    "Gemini authentication failed",
    "Gemini quota or rate limit reached",
    "Gemini summary request failed" -> error.message!!
    else -> "Could not generate a summary. Check your Gemini settings and connection, then try again."
}
