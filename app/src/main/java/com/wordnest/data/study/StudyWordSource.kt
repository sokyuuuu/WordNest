package com.wordnest.data.study

import com.wordnest.util.WordStatus
import kotlinx.coroutines.flow.Flow
import java.time.LocalDate

/**
 * Nguồn từ cho luồng học (Flashcard, Trắc nghiệm, Điền từ), Trang chủ và Thống kê.
 * Trả [Flow] để giao diện tự cập nhật ngay khi dữ liệu Room hoặc đồng bộ thay đổi.
 */
interface StudyWordSource {
    fun words(): Flow<List<StudyWord>>
    suspend fun save(word: StudyWord)
    suspend fun saveIdleDemotion(word: StudyWord, status: WordStatus, date: LocalDate): Boolean
}
