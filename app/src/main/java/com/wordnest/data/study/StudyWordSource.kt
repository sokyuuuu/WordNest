package com.wordnest.data.study

import kotlinx.coroutines.flow.Flow

/**
 * Nguồn từ chỉ đọc cho luồng học (Flashcard, Trắc nghiệm, Điền từ), Trang chủ và Thống kê.
 * Mọi cập nhật tiến độ SRS và lịch sử học đều đi qua [com.wordnest.data.repository.StudyReviewRepository].
 */
interface StudyWordSource {
    fun words(): Flow<List<StudyWord>>
}
