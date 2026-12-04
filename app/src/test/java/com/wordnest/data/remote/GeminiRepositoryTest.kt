package com.wordnest.data.remote

import com.google.firebase.ai.type.APINotConfiguredException
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * Kiểm thử đơn vị cho [GeminiRepository] bằng fake [AiModelTransport] (không gọi Gemini thật — T014, T015, T017, T018).
 */
class GeminiRepositoryTest {

    private class FakeTransport(
        private val handler: suspend (systemInstruction: String, turns: List<AiChatTurn>) -> String?,
    ) : AiModelTransport {
        val recordedCalls = mutableListOf<Pair<String, List<AiChatTurn>>>()
        override suspend fun generateContent(
            systemInstruction: String,
            turns: List<AiChatTurn>,
        ): String? {
            recordedCalls.add(systemInstruction to turns)
            return handler(systemInstruction, turns)
        }
    }

    @Test
    fun chat_sendsMultiTurnHistoryWithUserAndModelRolesAndTrimsExcessTurns() = runTest {
        val transport = FakeTransport { _, _ -> "Đây là ví dụ với airport." }
        val repo = GeminiRepository(transport = transport, onExampleGenerated = {})

        val history = listOf(
            AiChatTurn(AiChatRole.USER, "Nghĩa của airport là gì?"),
            AiChatTurn(AiChatRole.MODEL, "airport là sân bay (danh từ)."),
        )
        val result = repo.chat(history, "Cho thêm ví dụ với từ đó")

        assertTrue(result is AiResult.Success)
        assertEquals("Đây là ví dụ với airport.", (result as AiResult.Success).value)

        val (_, sentTurns) = transport.recordedCalls.single()
        assertEquals(3, sentTurns.size)
        assertEquals(AiChatRole.USER, sentTurns[0].role)
        assertEquals("Nghĩa của airport là gì?", sentTurns[0].text)
        assertEquals(AiChatRole.MODEL, sentTurns[1].role)
        assertEquals("airport là sân bay (danh từ).", sentTurns[1].text)
        assertEquals(AiChatRole.USER, sentTurns[2].role)
        assertEquals("Cho thêm ví dụ với từ đó", sentTurns[2].text)

        // Kiểm tra giới hạn số lượt và bỏ lượt MODEL mồ côi ở đầu khi cắt bớt
        val hugeHistory = (1..20).flatMap { i ->
            listOf(
                AiChatTurn(AiChatRole.USER, "u-$i"),
                AiChatTurn(AiChatRole.MODEL, "m-$i"),
            )
        }
        val bounded = GeminiRepository.buildBoundedTurns(hugeHistory, "latest")
        assertTrue(bounded.size <= GeminiRepository.MAX_HISTORY_TURNS + 1)
        assertEquals(AiChatRole.USER, bounded.first().role)
        assertEquals("latest", bounded.last().text)
    }

    @Test
    fun typedErrors_mapOfflineTimeoutQuotaConfigServerAndBlankResponseWithoutThrowing() = runTest {
        suspend fun assertErrorKind(
            throwable: Throwable?,
            rawText: String? = null,
            expectedKind: AiErrorKind,
            expectedRetryable: Boolean,
        ) {
            val repo = GeminiRepository(
                transport = FakeTransport { _, _ ->
                    if (throwable != null) throw throwable else rawText
                },
                onExampleGenerated = {},
            )
            val result = repo.chat(emptyList(), "hello")
            assertTrue("Expected Failure for $expectedKind", result is AiResult.Failure)
            val error = (result as AiResult.Failure).error
            assertEquals(expectedKind, error.kind)
            assertEquals(expectedRetryable, error.retryable)
            assertTrue(error.message.isNotBlank())
        }

        assertErrorKind(IOException("no network"), expectedKind = AiErrorKind.OFFLINE, expectedRetryable = true)
        assertErrorKind(SocketTimeoutException("timeout"), expectedKind = AiErrorKind.TIMEOUT, expectedRetryable = true)
        assertErrorKind(mock<RequestTimeoutException>(), expectedKind = AiErrorKind.TIMEOUT, expectedRetryable = true)
        assertErrorKind(mock<QuotaExceededException>(), expectedKind = AiErrorKind.QUOTA_EXCEEDED, expectedRetryable = true)
        assertErrorKind(mock<ServerException>(), expectedKind = AiErrorKind.SERVICE_UNAVAILABLE, expectedRetryable = true)
        assertErrorKind(mock<APINotConfiguredException>(), expectedKind = AiErrorKind.CONFIG_OR_PERMISSION, expectedRetryable = false)
        assertErrorKind(null, rawText = "   ", expectedKind = AiErrorKind.INVALID_RESPONSE, expectedRetryable = true)
    }

    @Test
    fun cancellationException_isAlwaysRethrown() = runTest {
        val repo = GeminiRepository(
            transport = FakeTransport { _, _ -> throw CancellationException("cancelled") },
            onExampleGenerated = {},
        )
        var rethrown = false
        try {
            repo.chat(emptyList(), "hello")
        } catch (_: CancellationException) {
            rethrown = true
        }
        assertTrue("CancellationException must not be swallowed", rethrown)
    }

    @Test
    fun generateClozeExample_retriesOnceOnlyOnMalformedJson_andStopsImmediatelyOnTransportError() = runTest {
        var analyticsCalls = 0
        var attempt = 0
        val parseRetryTransport = FakeTransport { _, _ ->
            attempt++
            if (attempt == 1) {
                "Not JSON at all"
            } else {
                """{"example": "We arrived at the ___ early.", "translation": "Chúng tôi đến sân bay sớm."}"""
            }
        }
        val repo = GeminiRepository(transport = parseRetryTransport, onExampleGenerated = { analyticsCalls++ })

        val ok = repo.generateClozeExample("airport", "Sân bay")
        assertTrue(ok is AiResult.Success)
        assertEquals("We arrived at the ___ early.", (ok as AiResult.Success).value.example)
        assertEquals(2, parseRetryTransport.recordedCalls.size)
        assertEquals(1, analyticsCalls)

        // Lỗi mạng/quota dừng ngay ở lần gọi đầu, trả lỗi có kiểu (không lặp lại vô ích)
        val quotaTransport = FakeTransport { _, _ -> throw mock<QuotaExceededException>() }
        val quotaRepo = GeminiRepository(transport = quotaTransport, onExampleGenerated = { analyticsCalls++ })
        val quotaRes = quotaRepo.generateClozeExample("airport", "Sân bay")
        assertTrue(quotaRes is AiResult.Failure)
        assertEquals(AiErrorKind.QUOTA_EXCEEDED, (quotaRes as AiResult.Failure).error.kind)
        assertEquals(1, quotaTransport.recordedCalls.size)
        assertEquals(1, analyticsCalls)

        // 2 lần trả JSON sai -> trả INVALID_RESPONSE có thể retry bởi người dùng
        val badJsonTransport = FakeTransport { _, _ -> """{"example": 123, "translation": true}""" }
        val badRepo = GeminiRepository(transport = badJsonTransport, onExampleGenerated = { analyticsCalls++ })
        val badRes = badRepo.generateClozeExample("airport", "Sân bay")
        assertTrue(badRes is AiResult.Failure)
        assertEquals(AiErrorKind.INVALID_RESPONSE, (badRes as AiResult.Failure).error.kind)
        assertTrue(badRes.error.retryable)
        assertEquals(2, badJsonTransport.recordedCalls.size)
        assertEquals(1, analyticsCalls)
    }

    @Test
    fun assistStudyWord_includesWordAndMeaningInSystemInstructionAndStripsMarkdown() = runTest {
        val transport = FakeTransport { _, _ -> "**airport** nghĩa là sân bay." }
        val repo = GeminiRepository(transport = transport, onExampleGenerated = {})

        val res = repo.assistStudyWord(
            word = "airport",
            meaning = "Sân bay",
            history = listOf(
                AiChatTurn(AiChatRole.USER, "Tạo câu ví dụ"),
                AiChatTurn(AiChatRole.MODEL, "The airport is busy."),
            ),
            userRequest = "Cho thêm 1 ví dụ ngắn nữa",
        )
        assertTrue(res is AiResult.Success)
        assertEquals("airport nghĩa là sân bay.", (res as AiResult.Success).value)
        val (sys, turns) = transport.recordedCalls.single()
        assertTrue(sys.contains("airport"))
        assertTrue(sys.contains("Sân bay"))
        assertEquals(3, turns.size)
        assertFalse(turns.any { it.text.contains("Xin chào") })
    }
}
