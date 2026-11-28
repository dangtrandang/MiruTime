package dev.mirutime.app.features.translation.data

import dev.mirutime.core.api.PluginError
import dev.mirutime.translator.ProviderId
import dev.mirutime.translator.TranslationError
import org.junit.Assert.assertEquals
import org.junit.Test

class ChapterTranslationDiagnosticsTest {
    @Test fun `typed failures expose only safe category and status`() {
        assertEquals("server" to 503, chapterFailureFields(TranslationError.Server(ProviderId.GEMINI, 503, "secret response")))
        assertEquals("auth" to null, chapterFailureFields(TranslationError.Auth(ProviderId.GEMINI, "secret key")))
        assertEquals("other" to null, chapterFailureFields(PluginError.ScriptError("secret prompt")))
    }
}
