package com.wordnest.data.catalog

import android.util.Log
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await

/**
 * Adapter Firestore chỉ đọc (read-only) cho Kho Tổ chính thức 004 (`officialDecks`):
 * - Truy vấn đúng hợp đồng 004: `whereEqualTo("visible", true).orderBy("order", ASCENDING)` với `Source.SERVER`.
 * - Không dùng `toObject(Deck::class.java)`, không đọc `collectionGroup("words")`, không có API ghi kho.
 * - Mọi document sai cấu trúc/kiểu/giới hạn bị loại nguyên bộ và ghi log chẩn đoán.
 */
class FirestoreOfficialDeckCatalogSource internal constructor(
    private val firestoreProvider: () -> FirebaseFirestore,
    private val rawFetcherOverride: (suspend () -> List<RawCatalogDocument>)?,
) : OfficialDeckCatalogSource {

    constructor(
        firestoreProvider: () -> FirebaseFirestore = { FirebaseFirestore.getInstance() },
    ) : this(
        firestoreProvider = firestoreProvider,
        rawFetcherOverride = null,
    )

    constructor(firestore: FirebaseFirestore) : this(
        firestoreProvider = { firestore },
        rawFetcherOverride = null,
    )

    override suspend fun fetchVisible(): RemoteCatalogFetchResult {
        val rawDocs = if (rawFetcherOverride != null) {
            rawFetcherOverride.invoke()
        } else {
            val snapshot = firestoreProvider()
                .collection(OfficialDeckCatalogContract.COLLECTION_NAME)
                .whereEqualTo("visible", true)
                .orderBy("order", Query.Direction.ASCENDING)
                .get(Source.SERVER)
                .await()

            snapshot.documents.map { doc ->
                RawCatalogDocument(
                    deckId = doc.id,
                    data = doc.data ?: emptyMap(),
                )
            }
        }
        return parseDocuments(rawDocs)
    }

    internal fun parseDocuments(documents: List<RawCatalogDocument>): RemoteCatalogFetchResult {
        val validDecks = ArrayList<OfficialDeckDto>(documents.size)
        var droppedInvalid = 0

        for (doc in documents) {
            when (val res = OfficialDeckCatalogValidator.validateRemoteMap(doc.deckId, doc.data, requireVisibleTrue = true)) {
                is OfficialDeckValidationResult.Valid -> validDecks.add(res.deck)
                is OfficialDeckValidationResult.Invalid -> {
                    droppedInvalid++
                    runCatching {
                        Log.w(TAG, "Loại document officialDecks lỗi id=${res.deckId}: ${res.reason}")
                    }
                }
            }
        }

        return RemoteCatalogFetchResult(
            decks = OfficialDeckCatalogValidator.sortDecks(validDecks),
            droppedInvalidCount = droppedInvalid,
        )
    }

    private companion object {
        const val TAG = "FirestoreCatalogSource"
    }
}
