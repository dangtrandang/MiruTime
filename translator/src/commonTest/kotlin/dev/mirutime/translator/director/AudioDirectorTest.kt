package dev.mirutime.translator.director

import dev.mirutime.translator.ProviderId
import dev.mirutime.translator.TranslationProviderConfig
import dev.mirutime.translator.internal.KtorTranslationHttpClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

class AudioDirectorTest {

    @Test
    fun `tagger assigns stable qN ids to both skill quotes and dialogue quotes without shifting offsets`() {
        val blockText = "Hắn thi triển \"Vạn Kiếm Quy Tông\" rồi hét lớn: \"Chết đi!\""
        val tagged = DialogueCandidateTagger.tagBlocks(
            listOf(
                DirectorInputBlock(3, blockText),
                DirectorInputBlock(4, "— Cẩn thận phía sau! — Lâm Tuyết nhắc."),
            ),
        )

        assertEquals(3, tagged.candidates.size)
        assertEquals("q0", tagged.candidates[0].quoteId)
        assertEquals("\"Vạn Kiếm Quy Tông\"", tagged.candidates[0].rawText)
        assertEquals(
            "\"Vạn Kiếm Quy Tông\"",
            blockText.substring(tagged.candidates[0].startOffset, tagged.candidates[0].endOffset),
        )

        assertEquals("q1", tagged.candidates[1].quoteId)
        assertEquals("\"Chết đi!\"", tagged.candidates[1].rawText)
        assertEquals(
            "\"Chết đi!\"",
            blockText.substring(tagged.candidates[1].startOffset, tagged.candidates[1].endOffset),
        )

        assertEquals("q2", tagged.candidates[2].quoteId)
        assertEquals("— Cẩn thận phía sau!", tagged.candidates[2].rawText)
        assertTrue(tagged.taggedText.contains("<q0>\"Vạn Kiếm Quy Tông\"</q0>"))
        assertTrue(tagged.taggedText.contains("<q1>\"Chết đi!\"</q1>"))
    }

    @Test
    fun `active prompt context pulls mentioned archived characters and respects hard char budget`() {
        val cast = (1..30).map { i ->
            ActiveCharacterBrief(
                characterId = "npc_$i",
                canonicalName = "Nhân Vật Phụ $i",
                lastSeenChapter = 50 - i,
                stateSummary = "Ở thành Đông, trạng thái bình thường ".repeat(3),
            )
        } + ActiveCharacterBrief(
            characterId = "han_lao_ma",
            canonicalName = "Hàn Lão Ma",
            aliases = listOf("Lệ Phi Vũ"),
            gender = "MALE",
            lastSeenChapter = 2,
            stateSummary = "Ẩn cư ở Thiên Nam",
        )

        val context = ActivePromptContextBuilder.build(
            chapterIndex = 60,
            chapterText = "Trong bóng tối, cái tên Lệ Phi Vũ bỗng vang lên khiến mọi người biến sắc.",
            previousScene = PreviousSceneBrief(
                chapterIndex = 59,
                location = "Sơn cốc sương mù",
                presentIds = listOf("npc_1"),
                situation = "Đang chuẩn bị mở phong ấn cổ.",
            ),
            allCharacters = cast,
            recentEvents = listOf(
                ActiveEventBrief(58, "EVENT", "Phong ấn bắt đầu rạn nứt"),
                ActiveEventBrief(99, "REVEAL", "Bí mật tương lai ở chương 99 không được lọt vào"),
            ),
            maxContextChars = 1_400,
        )

        assertTrue(context.length <= 1_400, "context exceeded cap: ${context.length}")
        assertTrue(context.contains("id=han_lao_ma"), "mentioned old alias must pull archived character")
        assertFalse(context.contains("chương 99"), "future chapter events must be excluded")
    }

    @Test
    fun `GeminiAudioDirector filters out non-dialogue q0, low-confidence speaker, and low-confidence subtext`() = runTest {
        withContext(Dispatchers.Default) {
            var capturedBody = ""
            val innerPayload = AudioDirectorJson.codec.encodeToString(
                AudioDirectorOutput(
                    scenes = listOf(
                        DirectorSceneSegment(
                            startBlock = 10,
                            endBlock = 12,
                            location = "Rừng Trúc",
                            present = listOf("lam_tuyet", "unresolved:male_deep"),
                            situation = "Đối đầu với kẻ áo đen",
                            situationBasis = DirectorBasis.EXPLICIT,
                            subtext = "Suy đoán mơ hồ",
                            subtextConfidence = DirectorConfidence.LOW,
                        ),
                        DirectorSceneSegment(
                            startBlock = 0,
                            endBlock = 9,
                            location = "Chân núi",
                            present = listOf("lam_tuyet"),
                            situation = "Đang đi tuần",
                            situationBasis = DirectorBasis.EXPLICIT,
                            subtext = "Lâm Tuyết nghi có bẫy",
                            subtextConfidence = DirectorConfidence.MEDIUM,
                        ),
                    ),
                    dialogues = listOf(
                        DirectorDialogueAssignment(
                            q = "q1",
                            speaker = "lam_tuyet",
                            to = "unresolved:male_deep",
                            confidence = DirectorConfidence.HIGH,
                            basis = DirectorBasis.EXPLICIT,
                        ),
                        DirectorDialogueAssignment(
                            q = "q2",
                            speaker = "tran_phong",
                            confidence = DirectorConfidence.LOW,
                            basis = DirectorBasis.INFERRED,
                        ),
                        DirectorDialogueAssignment(
                            q = "q999",
                            speaker = "lam_tuyet",
                            confidence = DirectorConfidence.HIGH,
                            basis = DirectorBasis.EXPLICIT,
                        ),
                    ),
                ),
            )
            val mockResponse = buildJsonObject {
                putJsonArray("candidates") {
                    add(
                        buildJsonObject {
                            put("finishReason", "STOP")
                            putJsonObject("content") {
                                putJsonArray("parts") {
                                    add(buildJsonObject { put("text", innerPayload) })
                                }
                            }
                        },
                    )
                }
            }.toString()

            val engine = MockEngine { req ->
                capturedBody = req.body.toByteArray().decodeToString()
                respond(
                    content = mockResponse,
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            }
            val director = GeminiAudioDirector(
                http = KtorTranslationHttpClient(HttpClient(engine)),
                config = TranslationProviderConfig(ProviderId.GEMINI, apiKeys = listOf("test-key")),
            )

            val result = director.analyzeChapter(
                chapterIndex = 5,
                blocks = listOf(
                    DirectorInputBlock(0, "Lâm Tuyết thi triển \"Băng Tâm Quyết\"."),
                    DirectorInputBlock(5, "\"Ai đó?!\" Nàng quát."),
                    DirectorInputBlock(11, "\"Hừ...\" Một tiếng thở khẽ."),
                ),
                activeContext = "=== KNOWN CHARACTERS ===\n- id=lam_tuyet | name=Lâm Tuyết",
                targetLanguage = "vi",
            )

            assertTrue(result.isSuccess, "Expected success but got: ${result.exceptionOrNull()}")
            val out = result.getOrThrow()
            assertTrue(capturedBody.contains("<q0>"))
            // Scenes sorted chronologically by startBlock, clamped to [0..11], low-confidence subtext cleared.
            assertEquals(2, out.scenes.size)
            assertEquals(0, out.scenes[0].startBlock)
            assertEquals("Lâm Tuyết nghi có bẫy", out.scenes[0].subtext)
            assertEquals(10, out.scenes[1].startBlock)
            assertEquals(11, out.scenes[1].endBlock)
            assertNull(out.scenes[1].subtext)

            // Only q1 survives: q0 was omitted (skill name), q2 had LOW confidence, q999 doesn't exist.
            assertEquals(1, out.dialogues.size)
            assertEquals("q1", out.dialogues.single().q)
            assertEquals("lam_tuyet", out.dialogues.single().speaker)
        }
    }
}
