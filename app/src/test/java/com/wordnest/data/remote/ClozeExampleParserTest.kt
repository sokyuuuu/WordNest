package com.wordnest.data.remote

import org.junit.Assert.*
import org.junit.Test

class ClozeExampleParserTest {

    // TC01: JSON hợp lệ
    @Test
    fun validJson_returnsExample() {
        val raw = """
            {
                "example": "We arrived at the ___ early.",
                "translation": "Chúng tôi đến sân bay sớm."
            }
        """.trimIndent()

        val result = ClozeExampleParser.parse(raw, "airport")

        assertNotNull(result)
        assertEquals(
            "We arrived at the ___ early.",
            result?.example
        )
        assertEquals(
            "Chúng tôi đến sân bay sớm.",
            result?.translation
        )
    }

    // TC02: JSON có Markdown
    @Test
    fun markdownJson_returnsExample() {
        val raw = """
            ```json
            {
                "example": "I eat an ___ every day.",
                "translation": "Tôi ăn một quả táo mỗi ngày."
            }
            ```
        """.trimIndent()

        assertNotNull(
            ClozeExampleParser.parse(raw, "apple")
        )
    }

    // TC03: JSON không hợp lệ
    @Test
    fun invalidJson_returnsNull() {
        assertNull(
            ClozeExampleParser.parse(
                "Invalid JSON",
                "airport"
            )
        )
    }

    // TC04: Không có chỗ trống
    @Test
    fun missingBlank_returnsNull() {
        val raw = """
            {
                "example": "We arrived early.",
                "translation": "Chúng tôi đến sớm."
            }
        """.trimIndent()

        assertNull(
            ClozeExampleParser.parse(raw, "airport")
        )
    }

    // TC05: Có nhiều chỗ trống
    @Test
    fun multipleBlanks_returnsNull() {
        val raw = """
            {
                "example": "I went to ___ with ___.",
                "translation": "Tôi đã đi cùng bạn."
            }
        """.trimIndent()

        assertNull(
            ClozeExampleParser.parse(raw, "airport")
        )
    }

    // TC06: Câu hỏi chứa đáp án
    @Test
    fun exposedAnswer_returnsNull() {
        val raw = """
            {
                "example": "The airport is near the ___.",
                "translation": "Sân bay ở gần đó."
            }
        """.trimIndent()

        assertNull(
            ClozeExampleParser.parse(raw, "airport")
        )
    }

    // TC07: Thiếu bản dịch
    @Test
    fun missingTranslation_returnsNull() {
        val raw = """
            {
                "example": "I went to the ___."
            }
        """.trimIndent()

        assertNull(
            ClozeExampleParser.parse(raw, "airport")
        )
    }

    // TC08: Bản dịch rỗng
    @Test
    fun emptyTranslation_returnsNull() {
        val raw = """
            {
                "example": "I went to the ___.",
                "translation": ""
            }
        """.trimIndent()

        assertNull(
            ClozeExampleParser.parse(raw, "airport")
        )
    }

    // TC09: Từ vựng đầu vào rỗng
    @Test
    fun emptyWord_returnsNull() {
        val raw = """
            {
                "example": "I went to the ___.",
                "translation": "Tôi đã đi đến đó."
            }
        """.trimIndent()

        assertNull(
            ClozeExampleParser.parse(raw, "")
        )
    }

    // TC10: Đáp án viết hoa vẫn bị phát hiện
    @Test
    fun uppercaseAnswer_returnsNull() {
        val raw = """
            {
                "example": "AIRPORT is near the ___.",
                "translation": "Sân bay ở gần đó."
            }
        """.trimIndent()

        assertNull(
            ClozeExampleParser.parse(raw, "airport")
        )
    }

    // TC11: Từ chối kiểu không phải chuỗi (số, boolean, mảng, object, null)
    @Test
    fun nonStringJsonFields_returnsNull() {
        val payloads = listOf(
            """{"example": 12345, "translation": "Bản dịch."}""",
            """{"example": "We went to the ___.", "translation": true}""",
            """{"example": null, "translation": "Bản dịch."}""",
            """{"example": "We went to the ___.", "translation": null}""",
            """{"example": ["We went to the ___."], "translation": "Bản dịch."}""",
            """{"example": {"text": "We went to the ___."}, "translation": "Bản dịch."}""",
        )
        for (raw in payloads) {
            assertNull("Must reject non-string field in $raw", ClozeExampleParser.parse(raw, "airport"))
        }
    }

    // TC12: Từ chối độ dài vượt giới hạn hoặc chỗ trống dính chữ / sai số gạch dưới
    @Test
    fun overLengthOrMalformedBlank_returnsNull() {
        val longExample = """{"example": "${"a ".repeat(260)}___.", "translation": "Bản dịch ngắn."}"""
        val longTranslation = """{"example": "I arrived at the ___.", "translation": "${"b".repeat(501)}"}"""
        val gluedBlank = """{"example": "I arrived at the___early.", "translation": "Tôi đến sân bay sớm."}"""
        val fourUnderscores = """{"example": "I arrived at the ____ early.", "translation": "Tôi đến sân bay sớm."}"""
        val twoUnderscores = """{"example": "I arrived at the __ early.", "translation": "Tôi đến sân bay sớm."}"""
        val blankInTranslation = """{"example": "I arrived at the ___ early.", "translation": "Tôi đến ___ sớm."}"""

        listOf(longExample, longTranslation, gluedBlank, fourUnderscores, twoUnderscores, blankInTranslation)
            .forEach { raw ->
                assertNull("Must reject malformed/over-length payload: $raw", ClozeExampleParser.parse(raw, "airport"))
            }
    }

    // TC13: Dựng câu tiếng Anh hoàn chỉnh và kiểm định vòng tròn qua ExampleHole
    @Test
    fun toCompletedSentence_reconstructsEnglishSentenceAndRoundTripsWithExampleHole() {
        val raw = """
            {
                "example": "We arrived at the ___ early.",
                "translation": "Chúng tôi đến sân bay sớm."
            }
        """.trimIndent()

        val cloze = ClozeExampleParser.parse(raw, "airport")!!
        val completed = ClozeExampleParser.toCompletedSentence(cloze, "airport")

        assertEquals("We arrived at the airport early.", completed)
        assertEquals("We arrived at the ___ early.", com.wordnest.util.ExampleHole.replace(completed, "airport"))
    }
}
