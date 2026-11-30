package com.wordnest.data.sync

import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.Setting
import com.wordnest.data.local.entity.StudyHistory
import com.wordnest.data.local.entity.Word

/**
 * Nguồn dữ liệu Cloud dùng cho đồng bộ.
 *
 * Tách thành interface để [FirestoreSyncManager] kiểm thử được mà không cần Firestore thật;
 * bản chạy thật là [FirestoreRemoteDataSource].
 */
interface SyncRemoteDataSource {

    /** Toàn bộ Tổ của người dùng trên Cloud (kể cả bản ghi đã xoá mềm). */
    suspend fun fetchDecks(userId: String): List<Deck>

    /** Toàn bộ từ của người dùng trên Cloud (kể cả bản ghi đã xoá mềm). */
    suspend fun fetchWords(userId: String): List<Word>

    /** Toàn bộ lịch sử học của người dùng trên Cloud. */
    suspend fun fetchStudyHistory(userId: String): List<StudyHistory>

    /** Cài đặt của người dùng trên Cloud; `null` nếu chưa từng đồng bộ. */
    suspend fun fetchSetting(userId: String): Setting?

    /** Ghi đè danh sách Tổ lên Cloud theo khoá `deckId`. */
    suspend fun uploadDecks(userId: String, decks: List<Deck>)

    /** Ghi đè danh sách từ lên Cloud theo khoá `wordId`. */
    suspend fun uploadWords(userId: String, words: List<Word>)

    /** Ghi danh sách lịch sử học lên Cloud theo khoá `entryId`. */
    suspend fun uploadStudyHistory(userId: String, entries: List<StudyHistory>)

    /** Ghi cài đặt của người dùng lên Cloud. */
    suspend fun uploadSetting(userId: String, setting: Setting)
}
