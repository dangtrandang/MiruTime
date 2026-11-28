package dev.mirutime.translator.director

/**
 * Deterministically pre-tags candidate dialogue spans (`<q0>...</q0>`, `<q1>...`)
 * before sending chapter blocks to the LLM. Because both Kotlin and the LLM
 * share the exact `<qN>` identifiers, non-dialogue quotes (skill names, titles,
 * emphasis) skipped by the LLM never shift subsequent quote indices or corrupt
 * reader character offsets.
 */
object DialogueCandidateTagger {

    private val QUOTE_PAIRS: Map<Char, Char> = mapOf(
        '"' to '"',
        '“' to '”',
        '「' to '」',
        '『' to '』',
        '«' to '»',
    )

    private const val MAX_QUOTE_LEN = 1_200

    fun tagBlocks(blocks: List<DirectorInputBlock>): TaggedChapterPrompt {
        val candidates = ArrayList<DialogueCandidateSpan>()
        val sb = StringBuilder()
        var nextQuoteIndex = 0

        for ((pos, block) in blocks.withIndex()) {
            val text = block.text
            if (text.isBlank()) continue
            val spans = findCandidateSpansInBlock(text)
            if (pos > 0 && sb.isNotEmpty()) sb.append("\n\n")
            sb.append('[').append(block.index).append("] ")

            var cursor = 0
            for ((start, end) in spans) {
                if (start > cursor) {
                    sb.append(text, cursor, start)
                }
                val qId = "q${nextQuoteIndex++}"
                val rawSpan = text.substring(start, end)
                candidates += DialogueCandidateSpan(
                    quoteId = qId,
                    blockIndex = block.index,
                    startOffset = start,
                    endOffset = end,
                    rawText = rawSpan,
                )
                sb.append('<').append(qId).append('>')
                sb.append(rawSpan)
                sb.append("</").append(qId).append('>')
                cursor = end
            }
            if (cursor < text.length) {
                sb.append(text, cursor, text.length)
            }
        }

        return TaggedChapterPrompt(
            taggedText = sb.toString(),
            candidates = candidates,
        )
    }

    internal fun findCandidateSpansInBlock(text: String): List<Pair<Int, Int>> {
        val spans = ArrayList<Pair<Int, Int>>()
        var lineStart = 0
        while (lineStart < text.length) {
            val nl = text.indexOf('\n', lineStart)
            val lineEnd = if (nl < 0) text.length else nl
            collectLineSpans(text, lineStart, lineEnd, spans)
            lineStart = if (nl < 0) text.length else nl + 1
        }
        return spans
    }

    private fun collectLineSpans(
        text: String,
        lineStart: Int,
        lineEnd: Int,
        out: MutableList<Pair<Int, Int>>,
    ) {
        var firstNonWs = lineStart
        while (firstNonWs < lineEnd && text[firstNonWs].isWhitespace()) firstNonWs++
        if (firstNonWs >= lineEnd) return

        // Case 1: Vietnamese / French dash-led dialogue line ("— Ngươi đi đâu?" or "- Đi thôi!")
        if (isDialogueDashStart(text, firstNonWs, lineEnd)) {
            // Check whether the line uses explicit quotes anyway; if not, treat the dash clause as a candidate.
            val hasQuote = (firstNonWs until lineEnd).any { text[it] in QUOTE_PAIRS }
            if (!hasQuote) {
                val end = findDashDialogueEnd(text, firstNonWs, lineEnd)
                if (end - firstNonWs >= 3) {
                    out += firstNonWs to end
                    return
                }
            }
        }

        // Case 2: Paired quotation marks inside the line.
        var i = firstNonWs
        while (i < lineEnd) {
            val openChar = text[i]
            val closeChar = QUOTE_PAIRS[openChar]
            if (closeChar != null) {
                val closeIdx = findClosingQuote(text, i + 1, lineEnd, openChar, closeChar)
                if (closeIdx > i + 1 && closeIdx + 1 - i <= MAX_QUOTE_LEN) {
                    val innerLen = closeIdx - (i + 1)
                    if (innerLen >= 1 && text.substring(i + 1, closeIdx).any { it.isLetterOrDigit() }) {
                        out += i to (closeIdx + 1)
                    }
                    i = closeIdx + 1
                    continue
                }
            }
            i++
        }
    }

    private fun isDialogueDashStart(text: String, idx: Int, lineEnd: Int): Boolean {
        val ch = text[idx]
        if (ch == '—' || ch == '–' || ch == '―') {
            return idx + 1 < lineEnd && !text[idx + 1].let { it == '—' || it == '-' }
        }
        if (ch == '-' && idx + 1 < lineEnd && text[idx + 1] == ' ') {
            // Avoid markdown bullet lists like "- a" with tiny single labels? Keep >=3 chars check.
            return idx + 2 < lineEnd && text[idx + 2].isLetter()
        }
        return false
    }

    private fun findDashDialogueEnd(text: String, start: Int, lineEnd: Int): Int {
        // Split before narrative attribution like ` — Lâm Tuyết nói.` if present after the opening dash.
        var bodyStart = start + 1
        while (bodyStart < lineEnd && text[bodyStart].isWhitespace()) bodyStart++
        val attributionSeparators = listOf(" — ", " – ", " - ")
        var earliest = lineEnd
        for (sep in attributionSeparators) {
            val pos = text.indexOf(sep, startIndex = bodyStart)
            if (pos in (bodyStart + 2) until earliest) {
                earliest = pos
            }
        }
        var end = earliest
        while (end > start && text[end - 1].isWhitespace()) end--
        return end
    }

    private fun findClosingQuote(
        text: String,
        from: Int,
        limit: Int,
        openChar: Char,
        closeChar: Char,
    ): Int {
        var depth = 1
        var i = from
        while (i < limit) {
            val c = text[i]
            if (openChar != closeChar && c == openChar) {
                depth++
            } else if (c == closeChar) {
                depth--
                if (depth == 0) return i
            }
            i++
        }
        return -1
    }
}
