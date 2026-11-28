package dev.mirutime.translator

import dev.mirutime.translator.internal.KtorTranslationHttpClient
import dev.mirutime.translator.internal.ProviderRequest
import dev.mirutime.translator.provider.GeminiProvider
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.TimeSource

class GeminiWholeChapterTest {
    @Test
    fun `whole chapter sent once regardless of output token budget`() = runTest {
        verify(maxTokens = 10, maxChars = null, truncateMulti = false, texts = listOf("a".repeat(1000), "b".repeat(1000)), expectedPosts = 1)
    }

    @Test
    fun `truncation bisects without retrying identical request`() = runTest {
        verify(maxTokens = 10, maxChars = null, truncateMulti = true, texts = listOf("one", "two"), expectedPosts = 3)
    }

    @Test
    fun `explicit budget still splits`() = runTest {
        verify(maxTokens = 10, maxChars = 40, truncateMulti = false, texts = listOf("one", "two"), expectedPosts = 2)
    }

    private suspend fun verify(maxTokens: Int, maxChars: Int?, truncateMulti: Boolean, texts: List<String>, expectedPosts: Int) = withContext(Dispatchers.Default) {
        var posts = 0
        val engine = MockEngine { request ->
            posts++
            val body = Json.parseToJsonElement(request.body.toByteArray().decodeToString()).jsonObject
            val input = body.getValue("contents").jsonArray[0].jsonObject.getValue("parts").jsonArray[0].jsonObject.getValue("text").jsonPrimitive.content
            val units = Json.parseToJsonElement(input).jsonArray
            val candidate = buildJsonObject {
                if (truncateMulti && units.size > 1) {
                    put("finishReason", "MAX_TOKENS")
                } else {
                    put("finishReason", "STOP")
                    putJsonObject("content") {
                        putJsonArray("parts") {
                            add(buildJsonObject {
                                put("text", buildJsonObject { put("translations", units) }.toString())
                            })
                        }
                    }
                }
            }
            respond(buildJsonObject { putJsonArray("candidates") { add(candidate) } }.toString(), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val provider = GeminiProvider(KtorTranslationHttpClient(HttpClient(engine)), TranslationProviderConfig(provider = ProviderId.GEMINI, apiKeys = listOf("key"), maxAttempts = 5, maxOutputTokens = maxTokens, maxCharsPerRequest = maxChars), TimeSource.Monotonic)
        val units = texts.mapIndexed { index, text -> TranslationUnit(index.toString(), text) }
        val result = provider.translate(ProviderRequest(units = units, source = LanguageCode.parse("en"), target = LanguageCode.parse("es"), prompt = null))
        assertEquals(units.associate { it.id to it.text }, result.translations)
        assertEquals(expectedPosts, posts)
    }
}
