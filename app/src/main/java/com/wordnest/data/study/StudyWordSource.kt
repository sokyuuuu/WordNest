package com.wordnest.data.study

import com.wordnest.util.WordStatus
import kotlinx.coroutines.flow.Flow

/**
 * Nguồn từ cho luồng học. Khi Room/Firestore được gắn vào, viết lại lớp triển khai này
 * theo Repository thay vì đổi chỗ gọi trong ViewModel và màn hình.
 */
interface StudyWordSource {
    /** Đồng bộ: chỉ dùng cho khởi tạo ban đầu (fallback). */
    fun words(): List<StudyWord>

    /** Đồng bộ: fire-and-forget save. */
    fun save(word: StudyWord)

    // ===== Suspend versions cho repo cloud (Firestore/Room) =====

    /** Pull toàn bộ danh sách từ (suspend) — dùng trong ViewModel init. */
    suspend fun pullAll(): List<StudyWord>

    /** Push 1 từ (suspend). */
    suspend fun push(word: StudyWord)

    /** Push nhiều từ (suspend). */
    suspend fun pushAll(words: List<StudyWord>)

    /** Real-time flow của từ (tùy chọn) — Firestore/Room có thể override. */
    val wordsFlow: Flow<List<StudyWord>>?
        get() = null
}