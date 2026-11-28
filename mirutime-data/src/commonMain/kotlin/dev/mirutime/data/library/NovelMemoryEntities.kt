package dev.mirutime.data.library

import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey

/**
 * Schema v16: Novel Memory (Direction A opening to Direction B) and per-chapter
 * AudioDirector scripts. Stored independently of translations so untranslated
 * books, free non-LLM translators, and cached chapters all work without
 * touching translation prompt hashes or caches.
 */
@Entity(
    tableName = "novel_characters",
    primaryKeys = ["bookId", "characterId"],
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["bookId"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["bookId", "lastSeenChapter"]),
        Index(value = ["bookId", "mergedIntoId"]),
    ],
)
data class NovelCharacterEntity(
    val bookId: Long,
    val characterId: String,
    val canonicalName: String,
    val aliasesJson: String = "[]",
    val gender: String = "UNKNOWN",
    val roleTier: String = "RECURRING",
    val traits: String = "",
    val voiceProfile: String = "narrator",
    val userVoiceId: String? = null,
    val voiceDisabled: Boolean = false,
    val firstSeenChapter: Int,
    val lastSeenChapter: Int,
    val lockedByUser: Boolean = false,
    val mergedIntoId: String? = null,
    val updatedAt: Long,
)

@Entity(
    tableName = "novel_character_states",
    primaryKeys = ["bookId", "characterId", "effectiveFromChapter"],
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["bookId"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["bookId", "effectiveFromChapter"]),
    ],
)
data class NovelCharacterStateEntity(
    val bookId: Long,
    val characterId: String,
    val effectiveFromChapter: Int,
    val affiliation: String = "",
    val location: String = "",
    val status: String = "",
    val goal: String = "",
    val basis: String = "EXPLICIT",
    val confidence: String = "HIGH",
    val lockedByUser: Boolean = false,
    val updatedAt: Long,
)

@Entity(
    tableName = "novel_relations",
    primaryKeys = ["bookId", "fromId", "toId", "effectiveFromChapter"],
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["bookId"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["bookId", "effectiveFromChapter"]),
    ],
)
data class NovelRelationEntity(
    val bookId: Long,
    val fromId: String,
    val toId: String,
    val effectiveFromChapter: Int,
    val relationLabel: String,
    val basis: String = "EXPLICIT",
    val confidence: String = "HIGH",
    val lockedByUser: Boolean = false,
    val updatedAt: Long,
)

@Entity(
    tableName = "novel_events",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["bookId"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["bookId", "chapterIndex"]),
    ],
)
data class NovelEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bookId: Long,
    val chapterIndex: Int,
    val kind: String = "EVENT",
    val summary: String,
    val involvedIdsJson: String = "[]",
    val basis: String = "EXPLICIT",
    val confidence: String = "HIGH",
    val updatedAt: Long,
)

@Entity(
    tableName = "novel_world_notes",
    primaryKeys = ["bookId", "noteId", "effectiveFromChapter"],
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["bookId"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["bookId", "effectiveFromChapter"]),
    ],
)
data class NovelWorldNoteEntity(
    val bookId: Long,
    val noteId: String,
    val effectiveFromChapter: Int,
    val category: String = "LORE",
    val name: String,
    val summary: String,
    val basis: String = "EXPLICIT",
    val confidence: String = "HIGH",
    val lockedByUser: Boolean = false,
    val updatedAt: Long,
)

@Entity(
    tableName = "chapter_audio_scripts",
    foreignKeys = [
        ForeignKey(
            entity = ChapterEntity::class,
            parentColumns = ["chapterId"],
            childColumns = ["chapterId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class ChapterAudioScriptEntity(
    @PrimaryKey val chapterId: Long,
    val sourceHash: String,
    val schemaVersion: Int,
    val scenesJson: String = "[]",
    val dialoguesJson: String = "[]",
    val bgmMood: String? = null,
    val ambience: String? = null,
    val updatedAt: Long,
)
