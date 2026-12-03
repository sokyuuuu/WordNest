package com.wordnest.util

import com.wordnest.data.study.StudyWord
import kotlin.random.Random

/**
 * Một câu trắc nghiệm (F12): mỗi câu có 4 đáp án, đúng 1 đáp án.
 */
data class QuizQuestion(
    val word: StudyWord,
    val options: List<String>,
    val correctIndex: Int,
)

private const val OPTION_COUNT = 4

private fun String.meaningKey(): String = trim().lowercase()

private fun List<StudyWord>.quizMeanings(): List<String> =
    map { it.meaning }.distinctBy { it.meaningKey() }

internal fun canBuildQuiz(words: List<StudyWord>): Boolean =
    words.quizMeanings().size >= OPTION_COUNT

/**
 * Tạo bộ câu hỏi trắc nghiệm từ danh sách từ của một Tổ (F12).
 *
 * - Trả về danh sách rỗng nếu không có đủ 4 nghĩa khác nhau.
 * - Các đáp án không trùng nhau (TC12-04).
 * - Theo Figma: hiện từ (term), người học chọn NGHĨA tiếng Việt đúng —
 *   đáp án sai là nghĩa của 3 từ khác.
 */
fun buildQuizQuestions(
    words: List<StudyWord>,
    seed: Long = System.nanoTime(),
): List<QuizQuestion> {
    val meanings = words.quizMeanings()
    if (meanings.size < OPTION_COUNT) return emptyList()
    val random = Random(seed)

    return words.shuffled(random).map { word ->
        val correctMeaning = word.meaning.meaningKey()
        val distractors = meanings
            .filter { it.meaningKey() != correctMeaning }
            .shuffled(random)
            .take(OPTION_COUNT - 1)
        val options = (distractors + word.meaning).shuffled(random)
        QuizQuestion(word, options, options.indexOf(word.meaning))
    }
}
