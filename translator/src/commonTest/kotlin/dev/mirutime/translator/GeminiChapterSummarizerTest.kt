package dev.mirutime.translator

import dev.mirutime.translator.internal.KtorTranslationHttpClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class GeminiChapterSummarizerTest {
    @Test fun `sends chapter and language and returns summary`() = runTest { withContext(Dispatchers.Default) {
        var requestBody = ""
        val engine = MockEngine { request ->
            requestBody = request.body.toByteArray().decodeToString()
            assertEquals("key", request.headers["x-goog-api-key"])
            assertTrue(request.url.toString().contains("custom-model:generateContent"))
            respond("""{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"Summary"}]}}]}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val summarizer = GeminiChapterSummarizer(KtorTranslationHttpClient(HttpClient(engine)), TranslationProviderConfig(ProviderId.GEMINI, apiKeys = listOf("key"), model = "custom-model"))
        assertEquals("Summary", summarizer.summarize("Chapter text", "French").getOrThrow())
        assertTrue(requestBody.contains("Chapter text")); assertTrue(requestBody.contains("French"))
    } }

    @Test fun `truncated blocked and malformed responses fail`() = runTest { withContext(Dispatchers.Default) {
        for (body in listOf("""{"candidates":[{"finishReason":"MAX_TOKENS"}]}""", """{"promptFeedback":{"blockReason":"SAFETY"}}""", "not json")) {
            val engine = MockEngine { respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json")) }
            val summarizer = GeminiChapterSummarizer(KtorTranslationHttpClient(HttpClient(engine)), TranslationProviderConfig(ProviderId.GEMINI, apiKeys = listOf("key"), maxAttempts = 1))
            assertTrue(summarizer.summarize("text", "en").isFailure)
        }
    } }

    @Test fun `cancellation propagates`() = runTest { withContext(Dispatchers.Default) {
        val engine = MockEngine { throw CancellationException("cancel") }
        val summarizer = GeminiChapterSummarizer(KtorTranslationHttpClient(HttpClient(engine)), TranslationProviderConfig(ProviderId.GEMINI, apiKeys = listOf("key"), maxAttempts = 1))
        assertFailsWith<CancellationException> { summarizer.summarize("text", "en") }
    } }
}

