package com.wordnest.data.catalog

import com.google.android.gms.tasks.Tasks
import com.google.firebase.Timestamp
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.Source
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FirestoreOfficialDeckCatalogSourceTest {

    private fun validWord(
        term: String = "airport",
        meaning: String = "Sân bay",
        phonetic: String? = "/ˈeəpɔːt/",
        example: String? = "I go to the airport.",
        note: String? = null,
        status: String = "egg",
    ): Map<String, Any?> = linkedMapOf(
        "term" to term,
        "meaning" to meaning,
        "phonetic" to phonetic,
        "example" to example,
        "note" to note,
        "status" to status,
    )

    private fun validDoc(
        id: String,
        name: String,
        category: String = "Chủ đề",
        order: Long = 1L,
        visible: Any? = true,
        version: String = "v2.0",
        words: List<Map<String, Any?>> = listOf(validWord()),
        wordCount: Any? = words.size.toLong(),
    ) = RawCatalogDocument(
        deckId = id,
        data = linkedMapOf(
            "name" to name,
            "description" to "Mô tả $name",
            "category" to category,
            "icon" to "plane",
            "color" to "mint",
            "version" to version,
            "visible" to visible,
            "order" to order,
            "wordCount" to wordCount,
            "words" to words,
            "createdAt" to Timestamp(1_760_000_000L, 0),
            "updatedAt" to Timestamp(1_760_000_100L, 0),
            "createdBy" to "admin-1",
            "updatedBy" to "admin-1",
        ),
    )

    @Test
    fun fetchVisible_queriesOfficialDecksVisibleTrueOrderAscFromServer_andSortsTieBreakById() = runTest {
        val firestore = Mockito.mock(FirebaseFirestore::class.java)
        val collection = Mockito.mock(CollectionReference::class.java)
        val filteredQuery = Mockito.mock(Query::class.java)
        val orderedQuery = Mockito.mock(Query::class.java)
        val querySnapshot = Mockito.mock(QuerySnapshot::class.java)

        val docB = Mockito.mock(DocumentSnapshot::class.java).apply {
            Mockito.`when`(id).thenReturn("deck-b")
            Mockito.`when`(data).thenReturn(validDoc("deck-b", "Bộ B", order = 2L, version = "2026-rev2").data)
        }
        val docA = Mockito.mock(DocumentSnapshot::class.java).apply {
            Mockito.`when`(id).thenReturn("deck-a")
            Mockito.`when`(data).thenReturn(validDoc("deck-a", "Bộ A", order = 2L, version = "v1").data)
        }
        val docEmpty = Mockito.mock(DocumentSnapshot::class.java).apply {
            Mockito.`when`(id).thenReturn("deck-empty")
            Mockito.`when`(data).thenReturn(
                validDoc("deck-empty", "Bộ 0 từ", order = 1L, words = emptyList(), wordCount = 0L).data,
            )
        }

        Mockito.`when`(firestore.collection("officialDecks")).thenReturn(collection)
        Mockito.`when`(collection.whereEqualTo("visible", true)).thenReturn(filteredQuery)
        Mockito.`when`(filteredQuery.orderBy("order", Query.Direction.ASCENDING)).thenReturn(orderedQuery)
        Mockito.`when`(orderedQuery.get(Source.SERVER)).thenReturn(Tasks.forResult(querySnapshot))
        Mockito.`when`(querySnapshot.documents).thenReturn(listOf(docB, docA, docEmpty))

        val source = FirestoreOfficialDeckCatalogSource(firestore)
        val result = source.fetchVisible()

        Mockito.verify(firestore).collection("officialDecks")
        Mockito.verify(collection).whereEqualTo("visible", true)
        Mockito.verify(filteredQuery).orderBy("order", Query.Direction.ASCENDING)
        Mockito.verify(orderedQuery).get(Source.SERVER)

        assertEquals(0, result.droppedInvalidCount)
        assertEquals(listOf("deck-empty", "deck-a", "deck-b"), result.decks.map { it.deckId })
        assertFalse("Zero-word visible deck is previewable but not cloneable", result.decks[0].canClone)
        assertTrue(result.decks[1].canClone)
        assertEquals("2026-rev2", result.decks[2].version)
    }

    @Test
    fun parseDocuments_dropsHiddenMalformedAndMismatchedDecksCompletely() {
        val source = FirestoreOfficialDeckCatalogSource(
            firestoreProvider = { error("Unused") },
            rawFetcherOverride = null,
        )

        val valid = validDoc("valid-1", "Du lịch", order = 1L)
        val hidden = validDoc("hidden-1", "Bộ ẩn", order = 2L, visible = false)
        val missingVisible = RawCatalogDocument(
            deckId = "no-visible",
            data = valid.data.toMutableMap().apply { remove("visible") },
        )
        val badWordCount = validDoc("bad-count", "Lệch số từ", order = 3L, wordCount = 5L)
        val badWordShape = validDoc(
            id = "bad-word",
            name = "Từ lỗi",
            order = 4L,
            words = listOf(
                validWord(term = "good", meaning = "tốt"),
                validWord(term = "bad", meaning = "sai", status = "mastered"),
            ),
            wordCount = 2L,
        )

        val result = source.parseDocuments(listOf(valid, hidden, missingVisible, badWordCount, badWordShape))

        assertEquals(1, result.decks.size)
        assertEquals("valid-1", result.decks.single().deckId)
        assertEquals(4, result.droppedInvalidCount)
    }

    @Test
    fun fetchVisible_propagatesFirestorePermissionDeniedError() = runTest {
        val firestore = Mockito.mock(FirebaseFirestore::class.java)
        val collection = Mockito.mock(CollectionReference::class.java)
        val filteredQuery = Mockito.mock(Query::class.java)
        val orderedQuery = Mockito.mock(Query::class.java)

        Mockito.`when`(firestore.collection("officialDecks")).thenReturn(collection)
        Mockito.`when`(collection.whereEqualTo("visible", true)).thenReturn(filteredQuery)
        Mockito.`when`(filteredQuery.orderBy("order", Query.Direction.ASCENDING)).thenReturn(orderedQuery)
        Mockito.`when`(orderedQuery.get(Source.SERVER)).thenReturn(
            Tasks.forException(
                FirebaseFirestoreException("Permission denied", FirebaseFirestoreException.Code.PERMISSION_DENIED),
            ),
        )

        val source = FirestoreOfficialDeckCatalogSource(firestore)
        var thrown: FirebaseFirestoreException? = null
        try {
            source.fetchVisible()
        } catch (ex: FirebaseFirestoreException) {
            thrown = ex
        }
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, thrown?.code)
    }
}
