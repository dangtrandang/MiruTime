package dev.mirutime.app.features.translation.data

import dev.mirutime.core.api.MiruError
import dev.mirutime.core.log.MiruLog
import dev.mirutime.translator.ProviderId
import dev.mirutime.translator.TranslationError

/** Only allowlisted fields: error messages, exceptions and request content are never logged. */
internal fun chapterFailureFields(error: MiruError?): Pair<String, Int?> = when (error) {
    is TranslationError.Auth -> "auth" to null
    is TranslationError.RateLimited -> "rate_limited" to null
    is TranslationError.Quota -> "quota" to null
    is TranslationError.InvalidRequest -> "invalid_request" to null
    is TranslationError.ContentBlocked -> "content_blocked" to null
    is TranslationError.Truncated -> "truncated" to null
    is TranslationError.InvalidResponse -> "invalid_response" to null
    is TranslationError.Network -> "network" to null
    is TranslationError.Server -> "server" to error.status
    is TranslationError.LocalNetworkRequired -> "local_network_required" to null
    is TranslationError.CleartextNotAllowed -> "cleartext_not_allowed" to null
    TranslationError.Cancelled -> "cancelled" to null
    else -> "other" to null
}

internal fun logChapterFailure(provider: ProviderId, type: String, status: Int?, startNanos: Long) {
    MiruLog.event(
        "translation", "chapter-failure",
        "provider" to provider,
        "error" to type,
        "status" to status,
        "elapsedMs" to ((System.nanoTime() - startNanos) / 1_000_000).coerceAtLeast(0),
    )
}
