package dev.mirutime.feature.reader.ui

import dev.mirutime.app.features.reader.document.BlockId
import dev.mirutime.app.features.reader.document.BlockKind
import dev.mirutime.app.features.reader.document.ReaderBlock
import dev.mirutime.app.features.reader.document.ReaderDocument
import dev.mirutime.feature.reader.api.ReaderChapterTranslation
import dev.mirutime.feature.reader.api.ReaderTranslationStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class ChapterSummaryTextTest {
    @Test fun showsOnlyKnownSafeFailures() {
        assertEquals("Gemini quota or rate limit reached", safeSummaryFailure(Exception("Gemini quota or rate limit reached")))
        assertEquals("Could not generate a summary. Check your Gemini settings and connection, then try again.", safeSummaryFailure(Exception("secret API key")))
    }

    @Test fun extractsTranslatedBlocksWhenAvailable() {
        val blocks = listOf(
            ReaderBlock(BlockId("chapter", 0), BlockKind.Heading, " Heading "),
            ReaderBlock(BlockId("chapter", 1), BlockKind.Paragraph, " First paragraph "),
            ReaderBlock(BlockId("chapter", 2), BlockKind.Image, "image.png"),
            ReaderBlock(BlockId("chapter", 3), BlockKind.Paragraph, "Last paragraph"),
        )
        val doc = ReaderDocument("book", "chapter", 0, "Heading", blocks)
        val entry = ReaderChapterTranslation(
            status = ReaderTranslationStatus.Ready,
            translations = mapOf(0 to "Tiêu đề", 1 to "Đoạn đầu", 3 to "Đoạn cuối"),
            configKey = "cfg",
            bookUrl = "book",
        )
        assertEquals(
            SummarySourceResult.Ready("Tiêu đề\n\nĐoạn đầu\n\nĐoạn cuối"),
            resolveSummarySource(doc, translationEnabled = true, translationEntry = entry),
        )
    }

    @Test fun waitsForTranslationBeforeSummarizingWhenEnabled() {
        val blocks = listOf(ReaderBlock(BlockId("chapter", 0), BlockKind.Paragraph, "Original"))
        val doc = ReaderDocument("book", "chapter", 0, "Title", blocks)
        assertEquals(
            SummarySourceResult.WaitingForTranslation,
            resolveSummarySource(doc, translationEnabled = true, translationEntry = null),
        )
        assertEquals(
            SummarySourceResult.WaitingForTranslation,
            resolveSummarySource(
                doc,
                translationEnabled = true,
                translationEntry = ReaderChapterTranslation(ReaderTranslationStatus.Loading, emptyMap(), "cfg", "book"),
            ),
        )
    }

    @Test fun reportsTranslationFailureUnlessOriginalFallbackAllowed() {
        val blocks = listOf(ReaderBlock(BlockId("chapter", 0), BlockKind.Paragraph, "Original"))
        val doc = ReaderDocument("book", "chapter", 0, "Title", blocks)
        val failed = ReaderChapterTranslation(ReaderTranslationStatus.Failed, emptyMap(), "cfg", "book")
        assertEquals(
            SummarySourceResult.TranslationFailed,
            resolveSummarySource(doc, translationEnabled = true, translationEntry = failed),
        )
        assertEquals(
            SummarySourceResult.Ready("Original"),
            resolveSummarySource(doc, translationEnabled = true, translationEntry = failed, allowOriginalFallback = true),
        )
    }
}
