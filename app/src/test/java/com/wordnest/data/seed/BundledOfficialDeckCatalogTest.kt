package com.wordnest.data.seed

import com.wordnest.BaseDbTest
import com.wordnest.data.catalog.OfficialDeckCatalogContract
import com.wordnest.data.catalog.OfficialDeckCatalogValidator
import com.wordnest.data.catalog.OfficialDeckValidationResult
import com.wordnest.data.local.entity.DeckStyle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BundledOfficialDeckCatalogTest : BaseDbTest() {

    @Test
    fun catalogDecks_containsFiveDecksAndFortyFourWords_matching004Contract() {
        val decks = BundledOfficialDeckCatalog.catalogDecks()
        assertEquals(5, decks.size)
        assertEquals(listOf(8, 10, 10, 8, 8), decks.map { it.words.size })
        assertEquals(44, decks.sumOf { it.words.size })
        assertEquals(
            listOf(
                "bundled:deck-basic",
                "bundled:deck-travel",
                "bundled:deck-ielts",
                "bundled:deck-it",
                "bundled:deck-birds",
            ),
            decks.map { it.deckId },
        )
        assertEquals(
            listOf("Từ vựng cơ bản", "Du lịch", "IELTS", "Công nghệ thông tin", "Các loài chim"),
            decks.map { it.name },
        )

        decks.forEachIndexed { index, deck ->
            assertTrue(deck.deckId.startsWith(OfficialDeckCatalogContract.BUNDLED_ID_PREFIX))
            assertEquals(index + 1, deck.order)
            assertEquals(deck.words.size, deck.wordCount)
            assertTrue(deck.visible)
            assertTrue(deck.canClone)
            assertTrue(deck.category in OfficialDeckCatalogContract.CATEGORIES)
            assertTrue(DeckStyle.isValidIcon(deck.icon))
            assertTrue(DeckStyle.isValidColor(deck.color))
            val validation = OfficialDeckCatalogValidator.validateDto(deck, requireVisibleTrue = true)
            assertTrue("Bundled deck ${deck.deckId} must be valid: $validation", validation is OfficialDeckValidationResult.Valid)
        }
    }

    @Test
    fun catalogDecks_hasZeroDatabaseSideEffects() = runTest {
        val usersBefore = db.userDao().getById(SampleDataSeeder.DEMO_USER_ID)
        val decksBefore = db.deckDao().countAllIncludingDeleted()
        val settingsBefore = db.settingDao().getByUserId(SampleDataSeeder.DEMO_USER_ID)

        val decks = BundledOfficialDeckCatalog.catalogDecks()
        assertEquals(5, decks.size)

        assertEquals(usersBefore, db.userDao().getById(SampleDataSeeder.DEMO_USER_ID))
        assertEquals(decksBefore, db.deckDao().countAllIncludingDeleted())
        assertEquals(settingsBefore, db.settingDao().getByUserId(SampleDataSeeder.DEMO_USER_ID))
    }
}
