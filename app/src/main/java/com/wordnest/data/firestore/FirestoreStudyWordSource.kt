package com.wordnest.data.firestore

import android.content.Context
import com.wordnest.data.firestore.CardProgress
import com.wordnest.data.study.StudyWord
import com.wordnest.data.study.StudyWordSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * Nguồn từ từ Firestore — dùng khi user đã đăng nhập.
 * Wrapper quanh FirestoreRepository để tuân thủ interface StudyWordSource.
 * - Chỉ hoạt động cho 1 deck cụ thể (deckId).
 * - words(): fallback sync (trả empty), khuyến khích dùng pullAll/wordsFlow
 * - save(): fire-and-forget push lên Firestore
 * - wordsFlow: real-time stream từ Firestore (join cards + progress)
 */
class FirestoreStudyWordSource(
    private val repo: FirestoreRepository,
    private val deckId: String,
) : StudyWordSource {

    private val scope = CoroutineScope(Dispatchers.IO)

    override fun words(): List<StudyWord> {
        // Sync fallback - trả empty, UI sẽ dùng wordsFlow hoặc pullAll()
        return emptyList()
    }

    override fun save(word: StudyWord) {
        // Fire-and-forget: launch coroutine để push
        scope.launch {
            repo.syncLocalToCloud(deckId, listOf(word))
        }
    }

    override suspend fun pullAll(): List<StudyWord> = repo.pullDeckAsStudyWords(deckId)

    override suspend fun push(word: StudyWord) {
        repo.syncLocalToCloud(deckId, listOf(word))
    }

    override suspend fun pushAll(words: List<StudyWord>) {
        repo.syncLocalToCloud(deckId, words)
    }

    /** Real-time flow: join cards + progress từ Firestore. */
    override val wordsFlow: Flow<List<StudyWord>> = MutableStateFlow<List<StudyWord>>(emptyList()).apply {
        // Khởi tạo: pull lần đầu
        scope.launch {
            try {
                val words = repo.pullDeckAsStudyWords(deckId)
                value = words
            } catch (e: Exception) {
                // keep empty
            }
        }
        // Lắng nghe real-time từ cardStream + progressStream
        scope.launch {
            repo.cardStream(deckId).collect { cards ->
                scope.launch {
                    try {
                        val progresses = repo.getProgressesOnce(cards.map { it.id!! })
                        val studyWords = cards.map { card ->
                            val prog: CardProgress? = progresses[card.id!!]
                            com.wordnest.data.study.StudyWord(
                                id = card.id!!,
                                term = card.term,
                                meaning = card.meaning,
                                phonetic = card.phonetic,
                                status = com.wordnest.data.firestore.FirestoreStatus.fromOrdinal(prog?.status ?: 0).let {
                                    when (it) {
                                        com.wordnest.data.firestore.FirestoreStatus.EGG -> com.wordnest.util.WordStatus.EGG
                                        com.wordnest.data.firestore.FirestoreStatus.CHICK -> com.wordnest.util.WordStatus.CHICK
                                        com.wordnest.data.firestore.FirestoreStatus.BIRD -> com.wordnest.util.WordStatus.BIRD
                                    }
                                },
                                lastReviewedAt = prog?.lastReviewedAt?.toLocalDate(),
                            )
                        }
                        value = studyWords
                    } catch (e: Exception) {
                        // keep previous
                    }
                }
            }
        }
    }.shareIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(5_000),
    )
}