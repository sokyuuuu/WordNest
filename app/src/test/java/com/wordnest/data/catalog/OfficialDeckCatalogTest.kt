package com.wordnest.data.catalog

import com.google.firebase.Timestamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class OfficialDeckCatalogTest {

    private fun validWordMap(
        term: Any? = "airport",
        meaning: Any? = "Sân bay",
        phonetic: Any? = "/ˈeəpɔːt/",
        example: Any? = "I go to the airport.",
        note: Any? = "Ghi chú",
        status: Any? = "egg",
    ): MutableMap<String, Any?> = linkedMapOf(
        "term" to term,
        "meaning" to meaning,
        "phonetic" to phonetic,
        "example" to example,
        "note" to note,
        "status" to status,
    )

    private fun validDeckMap(
        name: Any? = "Du lịch",
        description: Any? = "Từ vựng đi du lịch",
        category: Any? = "Chủ đề",
        icon: Any? = "plane",
        color: Any? = "mint",
        version: Any? = "v2.1-custom",
        visible: Any? = true,
        order: Any? = 2L,
        words: Any? = listOf(validWordMap()),
        wordCount: Any? = null,
        createdAt: Any? = Timestamp(1_760_000_000L, 0),
        updatedAt: Any? = Timestamp(1_760_000_100L, 500),
        createdBy: Any? = "admin-uid",
        updatedBy: Any? = "admin-uid",
    ): MutableMap<String, Any?> {
        val computedWordCount = wordCount ?: (words as? List<*>)?.size ?: 0
        return linkedMapOf(
            "name" to name,
            "description" to description,
            "category" to category,
            "icon" to icon,
            "color" to color,
            "version" to version,
            "visible" to visible,
            "order" to order,
            "wordCount" to computedWordCount,
            "words" to words,
            "createdAt" to createdAt,
            "updatedAt" to updatedAt,
            "createdBy" to createdBy,
            "updatedBy" to updatedBy,
        )
    }

    @Test
    fun validateRemoteMap_acceptsValidPayloadWithoutSchemaVersion_andTrimsNormalizesOptionalBlanks() {
        val word = linkedMapOf<String, Any?>(
            "term" to "  itinerary  ",
            "meaning" to "  lịch trình  ",
            "phonetic" to "   ",
            "example" to null,
            // note omitted on purpose — 004 tolerates missing optional fields as null
            "status" to "bird",
        )
        val result = OfficialDeckCatalogValidator.validateRemoteMap(
            deckId = "deck-travel",
            data = validDeckMap(
                name = "  Du lịch  ",
                description = "  Mô tả  ",
                version = "2026-Q4",
                words = listOf(word),
                wordCount = 1L,
            ),
        )

        assertTrue(result is OfficialDeckValidationResult.Valid)
        val deck = (result as OfficialDeckValidationResult.Valid).deck
        assertEquals("deck-travel", deck.deckId)
        assertEquals("Du lịch", deck.name)
        assertEquals("Mô tả", deck.description)
        assertEquals("2026-Q4", deck.version)
        assertEquals(1, deck.wordCount)
        assertTrue(deck.canClone)
        assertEquals(Instant.ofEpochSecond(1_760_000_000L, 0), deck.createdAt)
        assertEquals(Instant.ofEpochSecond(1_760_000_100L, 500), deck.updatedAt)

        val parsedWord = deck.words.single()
        assertEquals("itinerary", parsedWord.term)
        assertEquals("lịch trình", parsedWord.meaning)
        assertNull(parsedWord.phonetic)
        assertNull(parsedWord.example)
        assertNull(parsedWord.note)
        assertEquals("bird", parsedWord.sampleStatus)
    }

    @Test
    fun validateRemoteMap_acceptsZeroWordVisibleDeck_asPreviewableButNotCloneable() {
        val result = OfficialDeckCatalogValidator.validateRemoteMap(
            deckId = "deck-empty-visible",
            data = validDeckMap(words = emptyList<Map<String, Any?>>(), wordCount = 0),
        )

        assertTrue(result is OfficialDeckValidationResult.Valid)
        val deck = (result as OfficialDeckValidationResult.Valid).deck
        assertEquals(0, deck.wordCount)
        assertTrue(deck.isEmptyDeck)
        assertFalse(deck.canClone)
    }

    @Test
    fun validateRemoteMap_rejectsHiddenMissingOrWrongTypeFields() {
        assertTrue(
            OfficialDeckCatalogValidator.validateRemoteMap("d1", validDeckMap(visible = false))
                is OfficialDeckValidationResult.Invalid,
        )
        assertTrue(
            OfficialDeckCatalogValidator.validateRemoteMap("d2", validDeckMap(visible = "true"))
                is OfficialDeckValidationResult.Invalid,
        )
        assertTrue(
            OfficialDeckCatalogValidator.validateRemoteMap("d3", validDeckMap(name = "   "))
                is OfficialDeckValidationResult.Invalid,
        )
        assertTrue(
            OfficialDeckCatalogValidator.validateRemoteMap("d4", validDeckMap(category = "Unknown"))
                is OfficialDeckValidationResult.Invalid,
        )
        assertTrue(
            OfficialDeckCatalogValidator.validateRemoteMap("d5", validDeckMap(icon = "rocket"))
                is OfficialDeckValidationResult.Invalid,
        )
        assertTrue(
            OfficialDeckCatalogValidator.validateRemoteMap("d6", validDeckMap(color = "#FFC857"))
                is OfficialDeckValidationResult.Invalid,
        )
        assertTrue(
            OfficialDeckCatalogValidator.validateRemoteMap("d7", validDeckMap(order = 1.5))
                is OfficialDeckValidationResult.Invalid,
        )
        assertTrue(
            OfficialDeckCatalogValidator.validateRemoteMap("d8", validDeckMap(order = -1))
                is OfficialDeckValidationResult.Invalid,
        )
        assertTrue(
            OfficialDeckCatalogValidator.validateRemoteMap("d9", validDeckMap(order = 100_001))
                is OfficialDeckValidationResult.Invalid,
        )
        assertTrue(
            OfficialDeckCatalogValidator.validateRemoteMap("d10", validDeckMap(version = "a".repeat(33)))
                is OfficialDeckValidationResult.Invalid,
        )
        assertTrue(
            OfficialDeckCatalogValidator.validateRemoteMap("d11", validDeckMap(createdAt = "2026-12-03T00:00:00Z"))
                is OfficialDeckValidationResult.Invalid,
        )
        assertTrue(
            OfficialDeckCatalogValidator.validateRemoteMap("d12", validDeckMap(updatedBy = ""))
                is OfficialDeckValidationResult.Invalid,
        )
    }

    @Test
    fun validateRemoteMap_rejectsEntireDeckWhenSingleWordIsInvalidOrOverLimit_neverTruncates() {
        val overLimitName = "a".repeat(101)
        assertTrue(
            OfficialDeckCatalogValidator.validateRemoteMap("d-name", validDeckMap(name = overLimitName))
                is OfficialDeckValidationResult.Invalid,
        )

        val wordsWithOneBad = listOf(
            validWordMap(term = "good", meaning = "tốt"),
            validWordMap(term = "bad", meaning = "xấu", status = "unknown_stage"),
        )
        assertTrue(
            OfficialDeckCatalogValidator.validateRemoteMap("d-bad-word", validDeckMap(words = wordsWithOneBad, wordCount = 2))
                is OfficialDeckValidationResult.Invalid,
        )

        val wordsWithWrongOptionalType = listOf(
            validWordMap(term = "good", meaning = "tốt"),
            validWordMap(term = "wrong", meaning = "sai", phonetic = 12345),
        )
        assertTrue(
            OfficialDeckCatalogValidator.validateRemoteMap("d-opt-type", validDeckMap(words = wordsWithWrongOptionalType, wordCount = 2))
                is OfficialDeckValidationResult.Invalid,
        )

        val wordsWithOverLimitMeaning = listOf(
            validWordMap(term = "good", meaning = "tốt"),
            validWordMap(term = "long", meaning = "x".repeat(501)),
        )
        assertTrue(
            OfficialDeckCatalogValidator.validateRemoteMap("d-long-meaning", validDeckMap(words = wordsWithOverLimitMeaning, wordCount = 2))
                is OfficialDeckValidationResult.Invalid,
        )
    }

    @Test
    fun validateRemoteMap_rejectsWordCountMismatch_duplicateTermsNfcCaseInsensitive_andOver500Words() {
        // wordCount mismatch
        assertTrue(
            OfficialDeckCatalogValidator.validateRemoteMap(
                "d-mismatch",
                validDeckMap(words = listOf(validWordMap()), wordCount = 2),
            ) is OfficialDeckValidationResult.Invalid,
        )

        // Duplicate term (trim + NFC + case-insensitive)
        val nfdCafe = "Cafe\u0301"
        val nfcCafe = "caf\u00e9"
        val dupWords = listOf(
            validWordMap(term = nfdCafe, meaning = "quán cà phê 1"),
            validWordMap(term = "  $nfcCafe  ", meaning = "quán cà phê 2"),
        )
        assertTrue(
            OfficialDeckCatalogValidator.validateRemoteMap(
                "d-dup",
                validDeckMap(words = dupWords, wordCount = 2),
            ) is OfficialDeckValidationResult.Invalid,
        )

        // > 500 words rejected
        val tooMany = (1..501).map { i -> validWordMap(term = "word-$i", meaning = "nghĩa $i") }
        assertTrue(
            OfficialDeckCatalogValidator.validateRemoteMap(
                "d-501",
                validDeckMap(words = tooMany, wordCount = 501),
            ) is OfficialDeckValidationResult.Invalid,
        )
    }

    @Test
    fun sortDecks_ordersByOrderAscendingThenDeckIdAscending() {
        val base = (OfficialDeckCatalogValidator.validateRemoteMap("b", validDeckMap(order = 2)) as OfficialDeckValidationResult.Valid).deck
        val a = base.copy(deckId = "a", order = 2)
        val first = base.copy(deckId = "z", order = 1)
        val sorted = OfficialDeckCatalogValidator.sortDecks(listOf(base, a, first))
        assertEquals(listOf("z", "a", "b"), sorted.map { it.deckId })
    }
}
