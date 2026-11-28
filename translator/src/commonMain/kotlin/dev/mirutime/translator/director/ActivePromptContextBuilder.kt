package dev.mirutime.translator.director

/**
 * Builds a strictly bounded prompt context (`<= maxContextChars`, ~750-850 tokens)
 * for [GeminiAudioDirector] by combining:
 * 1. Immediate continuity from the previous chapter's final scene.
 * 2. Active Cast: up to [maxCastCount] characters (characters mentioned by name/alias
 *    in the current chapter text + main cast + most recently seen `<= chapterIndex`).
 * 3. Recent timeline (`ARC_SUMMARY` + latest `EVENT`/`REVEAL` `<= chapterIndex`).
 * 4. Relevant lightweight world notes.
 */
object ActivePromptContextBuilder {

    const val DEFAULT_MAX_CONTEXT_CHARS: Int = 3_200
    const val DEFAULT_MAX_CAST: Int = 15
    const val DEFAULT_MAX_EVENTS: Int = 8
    const val DEFAULT_MAX_NOTES: Int = 5

    private val VIETNAMESE_FOLD: Map<Char, Char> = buildMap {
        fun group(target: Char, chars: String) {
            for (c in chars) put(c, target)
        }
        group('a', "àáạảãâầấậẩẫăằắặẳẵ")
        group('e', "èéẹẻẽêềếệểễ")
        group('i', "ìíịỉĩ")
        group('o', "òóọỏõôồốộổỗơờớợởỡ")
        group('u', "ùúụủũưừứựửữ")
        group('y', "ỳýỵỷỹ")
        group('d', "đ")
    }

    internal fun normalizeForScan(raw: String): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(raw.length)
        var prevSpace = true
        for (ch in raw.lowercase()) {
            val folded = VIETNAMESE_FOLD[ch] ?: ch
            if (folded.code in 0x0300..0x036F) continue
            if (folded.isLetterOrDigit()) {
                sb.append(folded)
                prevSpace = false
            } else if (!prevSpace) {
                sb.append(' ')
                prevSpace = true
            }
        }
        return sb.toString().trim()
    }

    fun build(
        chapterIndex: Int,
        chapterText: String,
        previousScene: PreviousSceneBrief? = null,
        allCharacters: List<ActiveCharacterBrief> = emptyList(),
        recentEvents: List<ActiveEventBrief> = emptyList(),
        worldNotes: List<ActiveWorldNoteBrief> = emptyList(),
        maxContextChars: Int = DEFAULT_MAX_CONTEXT_CHARS,
        maxCastCount: Int = DEFAULT_MAX_CAST,
    ): String {
        val normalizedChapter = " ${normalizeForScan(chapterText)} "
        fun mentionedInChapter(terms: Iterable<String>): Boolean =
            terms.any { term ->
                val norm = normalizeForScan(term)
                norm.length >= 2 && normalizedChapter.contains(" $norm ")
            }

        val sb = StringBuilder()
        fun appendCapped(section: String): Boolean {
            if (section.isBlank()) return true
            if (sb.length + section.length <= maxContextChars) {
                sb.append(section)
                return true
            }
            val remaining = (maxContextChars - sb.length).coerceAtLeast(0)
            if (remaining > 48) {
                sb.append(section.take(remaining - 4).trimEnd()).append("...\n")
            }
            return false
        }

        // 1. Previous scene continuity
        if (previousScene != null &&
            (previousScene.location.isNotBlank() || previousScene.situation.isNotBlank())
        ) {
            val prevBlock = buildString {
                append("=== PREVIOUS SCENE (Ch.${previousScene.chapterIndex}) ===\n")
                if (previousScene.location.isNotBlank()) {
                    append("Location: ${previousScene.location.take(100)}\n")
                }
                if (previousScene.presentIds.isNotEmpty()) {
                    append("Present: ${previousScene.presentIds.joinToString(", ").take(120)}\n")
                }
                if (previousScene.situation.isNotBlank()) {
                    append("Situation: ${previousScene.situation.take(220)}\n")
                }
                append('\n')
            }
            if (!appendCapped(prevBlock)) return sb.toString().trim()
        }

        // 2. Active Cast selection (mentioned in chapter first, then MAIN, then recent <= chapterIndex)
        if (allCharacters.isNotEmpty()) {
            val mentioned = ArrayList<ActiveCharacterBrief>()
            val unmentioned = ArrayList<ActiveCharacterBrief>()
            for (ch in allCharacters) {
                if (mentionedInChapter(listOf(ch.canonicalName) + ch.aliases)) {
                    mentioned += ch
                } else {
                    unmentioned += ch
                }
            }
            val prioritizedUnmentioned = unmentioned.sortedWith(
                compareByDescending<ActiveCharacterBrief> { it.roleTier == "MAIN" }
                    .thenByDescending { it.lastSeenChapter <= chapterIndex }
                    .thenByDescending { it.lastSeenChapter },
            )
            val selectedCast = (mentioned + prioritizedUnmentioned).take(maxCastCount)
            if (selectedCast.isNotEmpty()) {
                val castSection = buildString {
                    append("=== KNOWN CHARACTERS (Reuse exact `id`!) ===\n")
                    for (c in selectedCast) {
                        append("- id=").append(c.characterId)
                        append(" | name=").append(c.canonicalName.take(40))
                        if (c.aliases.isNotEmpty()) {
                            append(" | aliases=").append(c.aliases.take(4).joinToString(",").take(60))
                        }
                        append(" | gender=").append(c.gender)
                        if (c.stateSummary.isNotBlank()) {
                            append(" | state=").append(c.stateSummary.take(90))
                        }
                        if (c.relationSummary.isNotEmpty()) {
                            append(" | rel=").append(c.relationSummary.take(80))
                        }
                        append('\n')
                    }
                    append('\n')
                }
                if (!appendCapped(castSection)) return sb.toString().trim()
            }
        }

        // 3. Recent timeline <= chapterIndex
        val validEvents = recentEvents
            .filter { it.chapterIndex <= chapterIndex && it.summary.isNotBlank() }
            .sortedWith(
                compareByDescending<ActiveEventBrief> { it.kind == "ARC_SUMMARY" }
                    .thenByDescending { it.chapterIndex },
            )
            .take(DEFAULT_MAX_EVENTS)
            .sortedBy { it.chapterIndex }

        if (validEvents.isNotEmpty()) {
            val timelineSection = buildString {
                append("=== TIMELINE UP TO CH.$chapterIndex ===\n")
                for (ev in validEvents) {
                    append("- [Ch.${ev.chapterIndex}][${ev.kind}] ${ev.summary.take(120)}\n")
                }
                append('\n')
            }
            if (!appendCapped(timelineSection)) return sb.toString().trim()
        }

        // 4. World notes (prioritize mentioned in chapter)
        if (worldNotes.isNotEmpty()) {
            val sortedNotes = worldNotes.sortedByDescending {
                mentionedInChapter(listOf(it.name))
            }.take(DEFAULT_MAX_NOTES)
            val notesSection = buildString {
                append("=== WORLD CONTEXT ===\n")
                for (n in sortedNotes) {
                    append("- [${n.category}] ${n.name.take(40)}: ${n.summary.take(100)}\n")
                }
            }
            appendCapped(notesSection)
        }

        return sb.toString().trim()
    }
}
