package dev.mirutime.data.library

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class NovelMemoryMergeGuardTest {
    private val tempDirs = mutableListOf<File>()

    @AfterTest
    fun tearDown() {
        tempDirs.forEach { it.deleteRecursively() }
    }

    @Test
    fun `entity resolution reuses existing character by alias, rejects unnamed NPCs, and respects lockedByUser`() {
        val existingLamTuyet = NovelCharacterEntity(
            bookId = 1L,
            characterId = "lam_tuyet",
            canonicalName = "Lâm Tuyết",
            aliasesJson = NovelMemoryCodec.encodeStringList(listOf("Tuyết Sư Tỷ")),
            gender = "FEMALE",
            roleTier = "MAIN",
            traits = "Thanh lãnh",
            voiceProfile = "female_soft",
            firstSeenChapter = 1,
            lastSeenChapter = 50,
            lockedByUser = true,
            updatedAt = 100L,
        )

        val delta = NovelMemoryDeltaInput(
            newCharacters = listOf(
                // AI mistakenly proposes a new ID for an alias of Lâm Tuyết
                NovelCharacterCandidate(
                    proposedId = "tuyet_su_ty_new",
                    name = "Tuyết Sư Tỷ",
                    gender = "MALE", // wrong gender should be ignored because lockedByUser=true!
                    confidence = "HIGH",
                    basis = "EXPLICIT",
                ),
                // Ephemeral / unnamed NPC must be rejected from DB characters
                NovelCharacterCandidate(
                    proposedId = "unresolved:male_deep",
                    name = "Kẻ áo đen",
                    confidence = "HIGH",
                    basis = "EXPLICIT",
                ),
                // Low-confidence character must be rejected
                NovelCharacterCandidate(
                    proposedId = "mystery_guy",
                    name = "Trương Vô Danh",
                    confidence = "LOW",
                    basis = "INFERRED",
                ),
                // Genuine named character
                NovelCharacterCandidate(
                    proposedId = "tran_phong_raw",
                    name = "Trần Phong",
                    aliases = listOf("Tiểu Phong"),
                    gender = "MALE",
                    voiceProfile = "male_young",
                    confidence = "HIGH",
                    basis = "EXPLICIT",
                ),
            ),
            states = listOf(
                // Re-analyzing chapter 20 when lastSeenChapter is already 50!
                NovelStateCandidate(
                    characterId = "tuyet_su_ty_new",
                    location = "Thanh Vân Đỉnh",
                    status = "Trúc Cơ Kỳ",
                    confidence = "HIGH",
                    basis = "EXPLICIT",
                ),
            ),
        )

        val plan = NovelMemoryMergeGuard.planMerge(
            bookId = 1L,
            chapterIndex = 20,
            now = 200L,
            delta = delta,
            existingCharacters = listOf(existingLamTuyet),
            existingStatesAtChapter = emptyList(),
            existingRelationsAtChapter = emptyList(),
            existingWorldNotesAtChapter = emptyList(),
        )

        // Only Trần Phong is created; Tuyết Sư Tỷ resolved to lam_tuyet and locked fields stayed intact!
        assertEquals(listOf("tran_phong"), plan.charactersToUpsert.map { it.characterId })
        assertEquals("lam_tuyet", plan.resolvedIdMap["tuyet_su_ty_new"])
        assertEquals(1, plan.statesToUpsert.size)
        assertEquals("lam_tuyet", plan.statesToUpsert.single().characterId)
        assertEquals(20, plan.statesToUpsert.single().effectiveFromChapter)
    }

    @Test
    fun `time-scoped queries prevent future spoilers and character merge redirects states and relations`() = runTest {
        val dir = Files.createTempDirectory("miru-novel-mem").toFile().also { tempDirs += it }
        val db = buildLibraryDatabase(libraryDatabaseBuilder(File(dir, "mem.db")))
        try {
            val repo = LibraryRepository(db.libraryDao())
            val bookId = repo.saveBook(
                BookEntity(
                    installId = "src",
                    url = "https://mem.test/b1",
                    title = "Novel",
                    author = "Author",
                    coverUrl = null,
                    contentType = "Novel",
                    rating = 5.0,
                    shelfId = "reading",
                    totalChapters = 100,
                    inLibrary = true,
                    addedAt = 1L,
                    updatedAt = 1L,
                    lastReadAt = null,
                    lastChapterId = null,
                    lastChapterIndex = null,
                    chapterListHash = null,
                    lastUpdateAt = null,
                    genresJson = "[]",
                ),
            )
            val chapters = repo.replaceChapters(
                bookId,
                listOf(
                    ChapterSeed(30, "https://mem.test/b1/30", "Ch 30"),
                    ChapterSeed(80, "https://mem.test/b1/80", "Ch 80"),
                ),
                at = 1L,
            )

            // Analyze Ch 30: Lâm Tuyết & Trần Phong are enemies; Tuyết Nhi appears separately
            repo.applyChapterDirectorAnalysis(
                bookId = bookId,
                chapterIndex = 30,
                now = 10L,
                script = ChapterAudioScriptEntity(chapters[0].chapterId, "h30", 1, "[]", "[]", updatedAt = 10L),
                delta = NovelMemoryDeltaInput(
                    newCharacters = listOf(
                        NovelCharacterCandidate("lam_tuyet", "Lâm Tuyết", gender = "FEMALE"),
                        NovelCharacterCandidate("tran_phong", "Trần Phong", gender = "MALE"),
                        NovelCharacterCandidate("tuyet_nhi", "Tuyết Nhi", gender = "FEMALE"),
                    ),
                    states = listOf(
                        NovelStateCandidate("lam_tuyet", affiliation = "Thanh Vân Môn", status = "Đệ tử nội môn"),
                    ),
                    relations = listOf(
                        NovelRelationCandidate("lam_tuyet", "tran_phong", "đối địch"),
                    ),
                    events = listOf(
                        NovelEventCandidate("EVENT", "Giao chiến ở chương 30", listOf("lam_tuyet", "tran_phong")),
                    ),
                ),
            )

            // Analyze Ch 80: Lâm Tuyết reveals new identity & becomes ally
            repo.applyChapterDirectorAnalysis(
                bookId = bookId,
                chapterIndex = 80,
                now = 20L,
                script = ChapterAudioScriptEntity(chapters[1].chapterId, "h80", 1, "[]", "[]", updatedAt = 20L),
                delta = NovelMemoryDeltaInput(
                    states = listOf(
                        NovelStateCandidate("tuyet_nhi", affiliation = "Ma Giáo", status = "Thánh nữ ẩn danh"),
                    ),
                    relations = listOf(
                        NovelRelationCandidate("lam_tuyet", "tran_phong", "đồng minh sinh tử"),
                    ),
                    events = listOf(
                        NovelEventCandidate("REVEAL", "Bí mật thân phận lộ diện ở chương 80", listOf("lam_tuyet")),
                    ),
                ),
            )

            // User merges duplicate `tuyet_nhi` -> `lam_tuyet`
            assertTrue(repo.mergeNovelCharacters(bookId, sourceId = "tuyet_nhi", targetId = "lam_tuyet", now = 30L))
            val activeChars = repo.novelCharacters(bookId, includeMerged = false)
            assertEquals(setOf("lam_tuyet", "tran_phong"), activeChars.map { it.characterId }.toSet())

            // Re-visiting Chapter 30: MUST see Ch.30 state/relations/events, NO Ch.80 spoilers!
            val statesAt30 = repo.novelCharacterStatesUpTo(bookId, upToChapter = 30)
            assertEquals("Thanh Vân Môn", statesAt30.single { it.characterId == "lam_tuyet" }.affiliation)
            val relsAt30 = repo.novelRelationsUpTo(bookId, upToChapter = 30)
            assertEquals("đối địch", relsAt30.single().relationLabel)
            val eventsAt30 = repo.novelEventsUpTo(bookId, upToChapter = 30)
            assertEquals(1, eventsAt30.size)
            assertTrue(eventsAt30.single().summary.contains("chương 30"))

            // At Chapter 80: sees merged state from `tuyet_nhi` ("Ma Giáo") and updated relation ("đồng minh sinh tử")!
            val statesAt80 = repo.novelCharacterStatesUpTo(bookId, upToChapter = 80)
            assertEquals("Ma Giáo", statesAt80.single { it.characterId == "lam_tuyet" }.affiliation)
            val relsAt80 = repo.novelRelationsUpTo(bookId, upToChapter = 80)
            assertEquals("đồng minh sinh tử", relsAt80.single().relationLabel)
        } finally {
            db.close()
        }
    }
}
