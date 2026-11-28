package dev.mirutime.translator.director

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

const val AUDIO_DIRECTOR_SCHEMA_VERSION: Int = 1

@Serializable
enum class DirectorConfidence { HIGH, MEDIUM, LOW }

@Serializable
enum class DirectorBasis { EXPLICIT, INFERRED }

data class DirectorInputBlock(
    val index: Int,
    val text: String,
)

data class DialogueCandidateSpan(
    val quoteId: String,
    val blockIndex: Int,
    val startOffset: Int,
    val endOffset: Int,
    val rawText: String,
)

data class TaggedChapterPrompt(
    val taggedText: String,
    val candidates: List<DialogueCandidateSpan>,
)

@Serializable
data class DirectorSceneSegment(
    val startBlock: Int,
    val endBlock: Int,
    val location: String = "",
    val present: List<String> = emptyList(),
    val situation: String = "",
    val situationBasis: DirectorBasis = DirectorBasis.EXPLICIT,
    val subtext: String? = null,
    val subtextConfidence: DirectorConfidence = DirectorConfidence.LOW,
)

@Serializable
data class DirectorDialogueAssignment(
    val q: String,
    val speaker: String,
    val to: String? = null,
    val confidence: DirectorConfidence = DirectorConfidence.HIGH,
    val basis: DirectorBasis = DirectorBasis.EXPLICIT,
)

@Serializable
data class DirectorCharacterDelta(
    val id: String,
    val name: String,
    val aliases: List<String> = emptyList(),
    val gender: String = "UNKNOWN",
    val tier: String = "RECURRING",
    val voice: String = "narrator",
    val traits: String = "",
    val confidence: DirectorConfidence = DirectorConfidence.HIGH,
    val basis: DirectorBasis = DirectorBasis.EXPLICIT,
)

@Serializable
data class DirectorAliasDelta(
    val id: String,
    val aliases: List<String> = emptyList(),
    val confidence: DirectorConfidence = DirectorConfidence.HIGH,
)

@Serializable
data class DirectorStateDelta(
    val id: String,
    val affiliation: String = "",
    val location: String = "",
    val status: String = "",
    val goal: String = "",
    val confidence: DirectorConfidence = DirectorConfidence.HIGH,
    val basis: DirectorBasis = DirectorBasis.EXPLICIT,
)

@Serializable
data class DirectorRelationDelta(
    val from: String,
    val to: String,
    val label: String,
    val confidence: DirectorConfidence = DirectorConfidence.HIGH,
    val basis: DirectorBasis = DirectorBasis.EXPLICIT,
)

@Serializable
data class DirectorEventDelta(
    val kind: String = "EVENT",
    val summary: String,
    val involved: List<String> = emptyList(),
    val confidence: DirectorConfidence = DirectorConfidence.HIGH,
    val basis: DirectorBasis = DirectorBasis.EXPLICIT,
)

@Serializable
data class DirectorWorldNoteDelta(
    val id: String,
    val category: String = "LORE",
    val name: String,
    val summary: String,
    val confidence: DirectorConfidence = DirectorConfidence.HIGH,
    val basis: DirectorBasis = DirectorBasis.EXPLICIT,
)

@Serializable
data class DirectorMemoryDelta(
    val aliasAdditions: List<DirectorAliasDelta> = emptyList(),
    val newCharacters: List<DirectorCharacterDelta> = emptyList(),
    val states: List<DirectorStateDelta> = emptyList(),
    val relations: List<DirectorRelationDelta> = emptyList(),
    val events: List<DirectorEventDelta> = emptyList(),
    val worldNotes: List<DirectorWorldNoteDelta> = emptyList(),
)

@Serializable
data class AudioDirectorOutput(
    val scenes: List<DirectorSceneSegment> = emptyList(),
    val dialogues: List<DirectorDialogueAssignment> = emptyList(),
    val memoryDelta: DirectorMemoryDelta = DirectorMemoryDelta(),
)

data class PreviousSceneBrief(
    val chapterIndex: Int,
    val location: String,
    val presentIds: List<String>,
    val situation: String,
)

data class ActiveCharacterBrief(
    val characterId: String,
    val canonicalName: String,
    val aliases: List<String> = emptyList(),
    val gender: String = "UNKNOWN",
    val roleTier: String = "RECURRING",
    val lastSeenChapter: Int = 0,
    val stateSummary: String = "",
    val relationSummary: String = "",
)

data class ActiveEventBrief(
    val chapterIndex: Int,
    val kind: String,
    val summary: String,
)

data class ActiveWorldNoteBrief(
    val noteId: String,
    val category: String,
    val name: String,
    val summary: String,
)

object AudioDirectorJson {
    val codec: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    fun encodeScenes(scenes: List<DirectorSceneSegment>): String =
        codec.encodeToString(scenes)

    fun decodeScenes(raw: String): List<DirectorSceneSegment> =
        runCatching { codec.decodeFromString<List<DirectorSceneSegment>>(raw) }
            .getOrDefault(emptyList())

    fun encodeDialogues(dialogues: List<DirectorDialogueAssignment>): String =
        codec.encodeToString(dialogues)

    fun decodeDialogues(raw: String): List<DirectorDialogueAssignment> =
        runCatching { codec.decodeFromString<List<DirectorDialogueAssignment>>(raw) }
            .getOrDefault(emptyList())
}
