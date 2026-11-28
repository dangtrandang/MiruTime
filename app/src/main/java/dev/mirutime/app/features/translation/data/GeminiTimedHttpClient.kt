package dev.mirutime.app.features.translation.data

import dev.mirutime.core.log.MiruLog
import dev.mirutime.translator.TranslationHttpClient
import io.ktor.client.statement.HttpResponse
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.TimeSource

/** Records only request sequence, status and duration; never URL, headers or text. */
internal class GeminiTimedHttpClient(private val delegate: TranslationHttpClient) : TranslationHttpClient {
    private val requests = AtomicLong()

    override suspend fun get(url: String, headers: Map<String, String>): HttpResponse =
        delegate.get(url, headers)

    override suspend fun post(url: String, body: String, contentType: String, headers: Map<String, String>): HttpResponse {
        if (headers.keys.none { it.equals("x-goog-api-key", ignoreCase = true) }) {
            return delegate.post(url, body, contentType, headers)
        }
        val number = requests.incrementAndGet()
        val start = TimeSource.Monotonic.markNow()
        var status: Int? = null
        try {
            return delegate.post(url, body, contentType, headers).also { status = it.status.value }
        } finally {
            MiruLog.event("translation", "gemini_http", "request" to number,
                "elapsed_ms" to start.elapsedNow().inWholeMilliseconds, "status" to status)
        }
    }
}
