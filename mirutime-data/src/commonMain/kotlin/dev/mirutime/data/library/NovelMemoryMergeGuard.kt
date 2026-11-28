package dev.mirutime.data.library

/**
 * Pure domain candidates emitted by AudioDirector before persistence. Kept in
 * `mirutime-data` (`commonMain`, zero platform/serialization dependencies) so
 * [NovelMemoryMergeGuard] can enforce entity resolution, confidence gates, user
 * locks, and chapter-timeline invariants atomically.
 */
data class NovelCharacterCandidate(
    val proposedId: String,
    val name: String,
    val aliases: List<String> = emptyList(),
    val gender: String = "UNKNOWN",
    val roleTier: String = "RECURRING",
    val voiceProfile: String = "narrator",
    val traits: String = "",
    val confidence: String = "HIGH",
    val basis: String = "EXPLICIT",
)

data class NovelAliasAddition(
    val characterId: String,
    val aliases: List<String>,
    val confidence: String = "HIGH",
)

data class NovelStateCandidate(
    val characterId: String,
    val affiliation: String = "",
    val location: String = "",
    val status: String = "",
    val goal: String = "",
    val confidence: String = "HIGH",
    val basis: String = "EXPLICIT",
)

data class NovelRelationCandidate(
    val fromId: String,
    val toId: String,
    val relationLabel: String,
    val confidence: String = "HIGH",
    val basis: String = "EXPLICIT",
)

data class NovelEventCandidate(
    val kind: String = "EVENT",
    val summary: String,
    val involvedIds: List<String> = emptyList(),
    val confidence: String = "HIGH",
    val basis: String = "EXPLICIT",
)

data class NovelWorldNoteCandidate(
    val noteId: String,
    val category: String = "LORE",
    val name: String,
    val summary: String,
    val confidence: String = "HIGH",
    val basis: String = "EXPLICIT",
)

data class NovelMemoryDeltaInput(
    val newCharacters: List<NovelCharacterCandidate> = emptyList(),
    val aliasAdditions: List<NovelAliasAddition> = emptyList(),
    val states: List<NovelStateCandidate> = emptyList(),
    val relations: List<NovelRelationCandidate> = emptyList(),
    val events: List<NovelEventCandidate> = emptyList(),
    val worldNotes: List<NovelWorldNoteCandidate> = emptyList(),
)

data class NovelMemoryMergePlan(
    val charactersToUpsert: List<NovelCharacterEntity>,
    val statesToUpsert: List<NovelCharacterStateEntity>,
    val relationsToUpsert: List<NovelRelationEntity>,
    val replaceChapterEvents: Boolean,
    val eventsForChapter: List<NovelEventEntity>,
    val worldNotesToUpsert: List<NovelWorldNoteEntity>,
    /** Maps any raw/alias/merged ID from AI output to the resolved canonical ID. */
    val resolvedIdMap: Map<String, String>,
)

/** Minimal RFC-8259 JSON string-array codec for `aliasesJson` / `involvedIdsJson`. */
object NovelMemoryCodec {
    fun encodeStringList(items: Collection<String>): String {
        val cleaned = items.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleaned.isEmpty()) return "[]"
        return cleaned.joinToString(prefix = "[", postfix = "]", separator = ",") { value ->
            buildString(value.length + 2) {
                append('"')
                for (ch in value) {
                    when (ch) {
                        '\\' -> append("\\\\")
                        '"' -> append("\\\"")
                        '\n' -> append("\\n")
                        '\r' -> append("\\r")
                        '\t' -> append("\\t")
                        else -> append(ch)
                    }
                }
                append('"')
            }
        }
    }

    fun decodeStringList(raw: String): List<String> {
        val s = raw.trim()
        if (s.length < 2 || s.first() != '[' || s.last() != ']') return emptyList()
        val out = ArrayList<String>()
        var i = 1
        val end = s.length - 1
        while (i < end) {
            while (i < end && (s[i].isWhitespace() || s[i] == ',')) i++
            if (i >= end) break
            if (s[i] != '"') return emptyList()
            i++
            val sb = StringBuilder()
            var closed = false
            while (i < end) {
                val c = s[i++]
                if (c == '"') {
                    closed = true
                    break
                }
                if (c == '\\' && i < end) {
                    when (val esc = s[i++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> if (i + 4 <= end) {
                            val code = s.substring(i, i + 4).toIntOrNull(16)
                            if (code != null) sb.append(code.toChar())
                            i += 4
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(c)
                }
            }
            if (!closed) return emptyList()
            val item = sb.toString().trim()
            if (item.isNotEmpty() && item !in out) out.add(item)
        }
        return out
    }
}

object NovelMemoryMergeGuard {

    private val EPHEMERAL_PREFIXES = listOf("unresolved:", "npc:", "unknown", "narrator")
    private val GENERIC_NPC_PATTERNS = setOf(
        "ke ao den", "nguoi bi an", "linh gac", "ten linh", "chu quan",
        "chuong quy", "nguoi qua duong", "dam dong", "lao gia",
        "thieu nien", "co gai", "nam tu", "nu tu", " han ", "y",
    )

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

    fun isEphemeralSpeaker(rawId: String?): Boolean {
        val cleaned = rawId?.trim()?.lowercase().orEmpty()
        if (cleaned.isEmpty()) return true
        return EPHEMERAL_PREFIXES.any { cleaned == it || cleaned.startsWith(it) }
    }

    /**
     * Pure-Kotlin deterministic key normalizer for Vietnamese, Latin, Cyrillic,
     * and CJK names (`"Lâm Tuyết"` -> `"lam_tuyet"`).
     */
    fun normalizeKey(raw: String): String {
        val trimmed = raw.trim().lowercase()
        if (trimmed.isEmpty()) return ""
        val sb = StringBuilder(trimmed.length)
        var prevUnderscore = true
        for (ch in trimmed) {
            val folded = VIETNAMESE_FOLD[ch] ?: ch
            // Skip combining diacritical marks (U+0300..U+036F) if NFD input arrives.
            if (folded.code in 0x0300..0x036F) continue
            if (folded.isLetterOrDigit()) {
                sb.append(folded)
                prevUnderscore = false
            } else if (!prevUnderscore) {
                sb.append('_')
                prevUnderscore = true
            }
        }
        if (sb.isNotEmpty() && sb[sb.length - 1] == '_') {
            sb.setLength(sb.length - 1)
        }
        return sb.toString()
    }

    fun normalizeMatchText(raw: String): String =
        normalizeKey(raw).replace('_', ' ').trim()

    fun followMergeChain(id: String, charactersById: Map<String, NovelCharacterEntity>): String {
        var current = id
        val visited = HashSet<String>()
        while (visited.add(current)) {
            val next = charactersById[current]?.mergedIntoId?.takeIf { it.isNotBlank() } ?: break
            current = next
        }
        return current
    }

    fun isAcceptableConfidence(confidence: String): Boolean {
        val upper = confidence.trim().uppercase()
        return upper == "HIGH" || upper == "MEDIUM"
    }

    fun normalizeBasis(basis: String): String =
        if (basis.trim().equals("INFERRED", ignoreCase = true)) "INFERRED" else "EXPLICIT"

    fun normalizeConfidence(confidence: String): String = when (confidence.trim().uppercase()) {
        "HIGH" -> "HIGH"
        "MEDIUM" -> "MEDIUM"
        else -> "LOW"
    }

    private fun looksLikeGenericUnnamedNpc(name: String): Boolean {
        val norm = normalizeMatchText(name)
        if (norm.length < 2) return true
        return norm in GENERIC_NPC_PATTERNS
    }

    /**
     * Evaluates an incoming [NovelMemoryDeltaInput] for [chapterIndex] against
     * existing database rows, enforcing:
     * 1. Entity resolution against existing IDs, canonical names, aliases, and `mergedIntoId`.
     * 2. Rejection of `LOW` confidence items and unnamed/ephemeral NPCs.
     * 3. Protection of `lockedByUser` rows and refusal to let `INFERRED` overwrite `EXPLICIT`.
     * 4. Timeline safety when re-visiting an earlier chapter (`lastSeenChapter` never regresses,
     *    future states/relations `> chapterIndex` are untouched).
     */
    fun planMerge(
        bookId: Long,
        chapterIndex: Int,
        now: Long,
        delta: NovelMemoryDeltaInput,
        existingCharacters: List<NovelCharacterEntity>,
        existingStatesAtChapter: List<NovelCharacterStateEntity>,
        existingRelationsAtChapter: List<NovelRelationEntity>,
        existingWorldNotesAtChapter: List<NovelWorldNoteEntity>,
    ): NovelMemoryMergePlan {
        val charsById = existingCharacters.associateBy { it.characterId }.toMutableMap()
        val nameIndex = HashMap<String, String>()
        existingCharacters.forEach { ch ->
            val targetId = followMergeChain(ch.characterId, charsById)
            normalizeMatchText(ch.canonicalName).takeIf { it.isNotEmpty() }?.let { key ->
                if (key !in nameIndex) nameIndex[key] = targetId
            }
            NovelMemoryCodec.decodeStringList(ch.aliasesJson).forEach { alias ->
                normalizeMatchText(alias).takeIf { it.isNotEmpty() }?.let { key ->
                    if (key !in nameIndex) nameIndex[key] = targetId
                }
            }
        }

        val resolvedIdMap = LinkedHashMap<String, String>()
        val upsertedCharacters = LinkedHashMap<String, NovelCharacterEntity>()

        fun resolveExisting(rawIdOrName: String): String? {
            val cleaned = rawIdOrName.trim()
            if (cleaned.isEmpty() || isEphemeralSpeaker(cleaned)) return null
            resolvedIdMap[cleaned]?.let { return it }
            if (cleaned in charsById) {
                return followMergeChain(cleaned, charsById).also { resolvedIdMap[cleaned] = it }
            }
            val slug = normalizeKey(cleaned)
            if (slug in charsById) {
                return followMergeChain(slug, charsById).also { resolvedIdMap[cleaned] = it }
            }
            val byName = nameIndex[normalizeMatchText(cleaned)]
            if (byName != null) {
                return followMergeChain(byName, charsById).also { resolvedIdMap[cleaned] = it }
            }
            return null
        }

        // 1. Process new character candidates (resolve duplicates first).
        for (candidate in delta.newCharacters) {
            if (!isAcceptableConfidence(candidate.confidence)) continue
            val cleanName = candidate.name.trim()
            if (cleanName.isEmpty() || isEphemeralSpeaker(candidate.proposedId)) continue
            if (looksLikeGenericUnnamedNpc(cleanName)) continue

            val matchedId = resolveExisting(candidate.proposedId)
                ?: resolveExisting(cleanName)
                ?: candidate.aliases.firstNotNullOfOrNull { resolveExisting(it) }

            if (matchedId != null) {
                resolvedIdMap[candidate.proposedId.trim()] = matchedId
                val current = upsertedCharacters[matchedId] ?: charsById[matchedId] ?: continue
                if (!current.lockedByUser) {
                    val mergedAliases = (
                        NovelMemoryCodec.decodeStringList(current.aliasesJson) +
                            candidate.aliases +
                            listOf(cleanName)
                        )
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && !it.equals(current.canonicalName, ignoreCase = true) }
                        .distinct()
                    val updated = current.copy(
                        aliasesJson = NovelMemoryCodec.encodeStringList(mergedAliases),
                        gender = if (current.gender == "UNKNOWN" && candidate.gender != "UNKNOWN") {
                            candidate.gender.uppercase()
                        } else {
                            current.gender
                        },
                        traits = current.traits.ifBlank { candidate.traits.trim() },
                        voiceProfile = if (current.voiceProfile == "narrator" && candidate.voiceProfile.isNotBlank()) {
                            candidate.voiceProfile.trim()
                        } else {
                            current.voiceProfile
                        },
                        firstSeenChapter = minOf(current.firstSeenChapter, chapterIndex),
                        lastSeenChapter = maxOf(current.lastSeenChapter, chapterIndex),
                        updatedAt = now,
                    )
                    charsById[matchedId] = updated
                    upsertedCharacters[matchedId] = updated
                    mergedAliases.forEach { alias ->
                        normalizeMatchText(alias).takeIf { it.isNotEmpty() }?.let { key ->
                            if (key !in nameIndex) nameIndex[key] = matchedId
                        }
                    }
                } else if (chapterIndex > current.lastSeenChapter || chapterIndex < current.firstSeenChapter) {
                    val updated = current.copy(
                        firstSeenChapter = minOf(current.firstSeenChapter, chapterIndex),
                        lastSeenChapter = maxOf(current.lastSeenChapter, chapterIndex),
                        updatedAt = now,
                    )
                    charsById[matchedId] = updated
                    upsertedCharacters[matchedId] = updated
                }
                continue
            }

            val normBasis = normalizeBasis(candidate.basis)
            val normConf = normalizeConfidence(candidate.confidence)
            if (normBasis == "INFERRED" && normConf != "HIGH") continue

            val baseSlug = normalizeKey(cleanName).ifEmpty { normalizeKey(candidate.proposedId) }
            if (baseSlug.isEmpty()) continue
            var finalId = baseSlug
            var suffix = 2
            while (finalId in charsById) {
                finalId = "${baseSlug}_$suffix"
                suffix++
            }
            val cleanAliases = candidate.aliases
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.equals(cleanName, ignoreCase = true) }
                .distinct()
            val entity = NovelCharacterEntity(
                bookId = bookId,
                characterId = finalId,
                canonicalName = cleanName,
                aliasesJson = NovelMemoryCodec.encodeStringList(cleanAliases),
                gender = candidate.gender.trim().uppercase().takeIf { it in setOf("MALE", "FEMALE") } ?: "UNKNOWN",
                roleTier = candidate.roleTier.trim().uppercase().takeIf { it in setOf("MAIN", "SUPPORTING", "RECURRING") } ?: "RECURRING",
                traits = candidate.traits.trim(),
                voiceProfile = candidate.voiceProfile.trim().ifBlank { "narrator" },
                firstSeenChapter = chapterIndex,
                lastSeenChapter = chapterIndex,
                lockedByUser = false,
                mergedIntoId = null,
                updatedAt = now,
            )
            charsById[finalId] = entity
            upsertedCharacters[finalId] = entity
            resolvedIdMap[candidate.proposedId.trim()] = finalId
            resolvedIdMap[finalId] = finalId
            nameIndex[normalizeMatchText(cleanName)] = finalId
            cleanAliases.forEach { alias ->
                normalizeMatchText(alias).takeIf { it.isNotEmpty() }?.let { key ->
                    if (key !in nameIndex) nameIndex[key] = finalId
                }
            }
        }

        // 2. Explicit alias additions.
        for (addition in delta.aliasAdditions) {
            if (!isAcceptableConfidence(addition.confidence)) continue
            val targetId = resolveExisting(addition.characterId) ?: continue
            val current = upsertedCharacters[targetId] ?: charsById[targetId] ?: continue
            if (current.lockedByUser) continue
            val mergedAliases = (NovelMemoryCodec.decodeStringList(current.aliasesJson) + addition.aliases)
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.equals(current.canonicalName, ignoreCase = true) }
                .distinct()
            val updated = current.copy(
                aliasesJson = NovelMemoryCodec.encodeStringList(mergedAliases),
                firstSeenChapter = minOf(current.firstSeenChapter, chapterIndex),
                lastSeenChapter = maxOf(current.lastSeenChapter, chapterIndex),
                updatedAt = now,
            )
            charsById[targetId] = updated
            upsertedCharacters[targetId] = updated
        }

        fun touchCharacterSighting(charId: String) {
            val current = upsertedCharacters[charId] ?: charsById[charId] ?: return
            if (chapterIndex < current.firstSeenChapter || chapterIndex > current.lastSeenChapter) {
                val updated = current.copy(
                    firstSeenChapter = minOf(current.firstSeenChapter, chapterIndex),
                    lastSeenChapter = maxOf(current.lastSeenChapter, chapterIndex),
                    updatedAt = now,
                )
                charsById[charId] = updated
                upsertedCharacters[charId] = updated
            }
        }

        // 3. Time-scoped character states at `effectiveFromChapter = chapterIndex`.
        val statesAtChapterById = existingStatesAtChapter.associateBy { it.characterId }
        val statesToUpsert = LinkedHashMap<String, NovelCharacterStateEntity>()
        for (state in delta.states) {
            if (!isAcceptableConfidence(state.confidence)) continue
            val charId = resolveExisting(state.characterId) ?: continue
            val existing = statesToUpsert[charId] ?: statesAtChapterById[charId]
            if (existing?.lockedByUser == true) continue
            val normBasis = normalizeBasis(state.basis)
            val normConf = normalizeConfidence(state.confidence)
            if (existing != null && existing.basis == "EXPLICIT" && normBasis == "INFERRED") continue
            if (state.affiliation.isBlank() && state.location.isBlank() && state.status.isBlank() && state.goal.isBlank()) {
                continue
            }
            touchCharacterSighting(charId)
            statesToUpsert[charId] = NovelCharacterStateEntity(
                bookId = bookId,
                characterId = charId,
                effectiveFromChapter = chapterIndex,
                affiliation = state.affiliation.trim().ifBlank { existing?.affiliation.orEmpty() },
                location = state.location.trim().ifBlank { existing?.location.orEmpty() },
                status = state.status.trim().ifBlank { existing?.status.orEmpty() },
                goal = state.goal.trim().ifBlank { existing?.goal.orEmpty() },
                basis = normBasis,
                confidence = normConf,
                lockedByUser = false,
                updatedAt = now,
            )
        }

        // 4. Time-scoped relations at `effectiveFromChapter = chapterIndex`.
        val relationsAtChapterByPair = existingRelationsAtChapter.associateBy { it.fromId to it.toId }
        val relationsToUpsert = LinkedHashMap<Pair<String, String>, NovelRelationEntity>()
        for (rel in delta.relations) {
            if (!isAcceptableConfidence(rel.confidence)) continue
            val fromId = resolveExisting(rel.fromId) ?: continue
            val toId = resolveExisting(rel.toId) ?: continue
            if (fromId == toId || rel.relationLabel.isBlank()) continue
            val key = fromId to toId
            val existing = relationsToUpsert[key] ?: relationsAtChapterByPair[key]
            if (existing?.lockedByUser == true) continue
            val normBasis = normalizeBasis(rel.basis)
            val normConf = normalizeConfidence(rel.confidence)
            if (existing != null && existing.basis == "EXPLICIT" && normBasis == "INFERRED") continue
            touchCharacterSighting(fromId)
            touchCharacterSighting(toId)
            relationsToUpsert[key] = NovelRelationEntity(
                bookId = bookId,
                fromId = fromId,
                toId = toId,
                effectiveFromChapter = chapterIndex,
                relationLabel = rel.relationLabel.trim(),
                basis = normBasis,
                confidence = normConf,
                lockedByUser = false,
                updatedAt = now,
            )
        }

        // 5. Events for `chapterIndex` (only EXPLICIT or HIGH confidence; never subtext).
        val eventsForChapter = delta.events.mapNotNull { ev ->
            val normConf = normalizeConfidence(ev.confidence)
            val normBasis = normalizeBasis(ev.basis)
            if (normConf == "LOW") return@mapNotNull null
            if (normBasis == "INFERRED" && normConf != "HIGH") return@mapNotNull null
            val summary = ev.summary.trim()
            if (summary.isEmpty()) return@mapNotNull null
            val kind = ev.kind.trim().uppercase().takeIf { it in setOf("EVENT", "REVEAL", "ARC_SUMMARY") } ?: "EVENT"
            val resolvedInvolved = ev.involvedIds.mapNotNull { resolveExisting(it) }.distinct()
            resolvedInvolved.forEach(::touchCharacterSighting)
            NovelEventEntity(
                bookId = bookId,
                chapterIndex = chapterIndex,
                kind = kind,
                summary = summary,
                involvedIdsJson = NovelMemoryCodec.encodeStringList(resolvedInvolved),
                basis = normBasis,
                confidence = normConf,
                updatedAt = now,
            )
        }.distinctBy { it.kind to normalizeMatchText(it.summary) }

        // 6. Direction-B lightweight world notes.
        val notesAtChapterById = existingWorldNotesAtChapter.associateBy { it.noteId }
        val notesToUpsert = LinkedHashMap<String, NovelWorldNoteEntity>()
        for (note in delta.worldNotes) {
            if (!isAcceptableConfidence(note.confidence)) continue
            val cleanName = note.name.trim()
            val cleanSummary = note.summary.trim()
            if (cleanName.isEmpty() || cleanSummary.isEmpty()) continue
            val noteId = normalizeKey(note.noteId).ifEmpty { normalizeKey(cleanName) }
            if (noteId.isEmpty()) continue
            val existing = notesToUpsert[noteId] ?: notesAtChapterById[noteId]
            if (existing?.lockedByUser == true) continue
            val normBasis = normalizeBasis(note.basis)
            val normConf = normalizeConfidence(note.confidence)
            if (existing != null && existing.basis == "EXPLICIT" && normBasis == "INFERRED") continue
            val category = note.category.trim().uppercase()
                .takeIf { it in setOf("LOCATION", "ITEM", "FACTION", "SKILL", "LORE") } ?: "LORE"
            notesToUpsert[noteId] = NovelWorldNoteEntity(
                bookId = bookId,
                noteId = noteId,
                effectiveFromChapter = chapterIndex,
                category = category,
                name = cleanName,
                summary = cleanSummary,
                basis = normBasis,
                confidence = normConf,
                lockedByUser = false,
                updatedAt = now,
            )
        }

        return NovelMemoryMergePlan(
            charactersToUpsert = upsertedCharacters.values.toList(),
            statesToUpsert = statesToUpsert.values.toList(),
            relationsToUpsert = relationsToUpsert.values.toList(),
            replaceChapterEvents = true,
            eventsForChapter = eventsForChapter,
            worldNotesToUpsert = notesToUpsert.values.toList(),
            resolvedIdMap = resolvedIdMap,
        )
    }
}
