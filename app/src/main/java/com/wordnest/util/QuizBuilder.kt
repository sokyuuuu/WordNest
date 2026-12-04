package com.wordnest.util

import com.wordnest.data.study.SrsDuePolicy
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

/** Đếm số nghĩa phân biệt sau chuẩn hóa (trim, gom khoảng trắng, lowercase ROOT; không bỏ dấu). */
fun countDistinctNormalizedMeanings(words: List<StudyWord>): Int =
    words.asSequence()
        .map { SrsDuePolicy.normalizeMeaningKey(it.meaning) }
        .filter { it.isNotEmpty() }
        .distinct()
        .count()

/**
 * Tạo bộ câu hỏi trắc nghiệm từ danh sách từ (giữ chữ ký cũ cho tương thích v1.0).
 */
fun buildQuizQuestions(
    words: List<StudyWord>,
    seed: Long = System.nanoTime(),
): List<QuizQuestion> = buildQuizQuestions(
    targets = words,
    answerBank = words,
    seed = seed,
    shuffleTargets = true,
)

/**
 * Tạo bộ câu hỏi trắc nghiệm với hai tập tách biệt [targets] (từ cần kiểm tra từ planner)
 * và [answerBank] (toàn bộ từ active trong phạm vi Tổ/tài khoản, chỉ dùng tạo đáp án nhiễu).
 *
 * - Yêu cầu [targets] không rỗng và [answerBank] có ít nhất 4 nghĩa phân biệt sau chuẩn hóa.
 * - Chọn 3 đáp án nhiễu có khóa chuẩn hóa khác nhau và khác nghĩa đúng của target.
 * - Xác định [QuizQuestion.correctIndex] bằng khóa chuẩn hóa thay vì `indexOf` chuỗi thô.
 */
fun buildQuizQuestions(
    targets: List<StudyWord>,
    answerBank: List<StudyWord>,
    seed: Long = System.nanoTime(),
    shuffleTargets: Boolean = false,
): List<QuizQuestion> {
    if (targets.isEmpty()) return emptyList()

    // Giữ một đại diện hiển thị cho mỗi khóa nghĩa chuẩn hóa trong ngân hàng.
    val bankByKey = LinkedHashMap<String, String>()
    for (candidate in answerBank) {
        val key = SrsDuePolicy.normalizeMeaningKey(candidate.meaning)
        if (key.isNotEmpty() && !bankByKey.containsKey(key)) {
            bankByKey[key] = candidate.meaning
        }
    }
    if (bankByKey.size < 4) return emptyList()

    val random = Random(seed)
    val orderedTargets = if (shuffleTargets) targets.shuffled(random) else targets

    val built = ArrayList<QuizQuestion>(orderedTargets.size)
    for (word in orderedTargets) {
        val question = buildQuizQuestionFromBankMap(word, bankByKey, random) ?: return emptyList()
        built.add(question)
    }
    return built
}

/**
 * Dựng đúng một câu trắc nghiệm cho [target] từ ngân hàng đáp án [answerBank] đã xác minh quyền.
 * Dùng khi cần tái dựng câu trên ngân hàng sống sau khi có từ nhiễu bị xóa/sửa giữa phiên (FR-005, FR-013).
 */
fun buildQuizQuestion(
    target: StudyWord,
    answerBank: List<StudyWord>,
    random: Random = Random.Default,
): QuizQuestion? {
    val bankByKey = LinkedHashMap<String, String>()
    for (candidate in answerBank) {
        val key = SrsDuePolicy.normalizeMeaningKey(candidate.meaning)
        if (key.isNotEmpty() && !bankByKey.containsKey(key)) {
            bankByKey[key] = candidate.meaning
        }
    }
    if (bankByKey.size < 4) return null
    return buildQuizQuestionFromBankMap(target, bankByKey, random)
}

private fun buildQuizQuestionFromBankMap(
    word: StudyWord,
    bankByKey: Map<String, String>,
    random: Random,
): QuizQuestion? {
    if (word.term.isBlank()) return null
    val targetKey = SrsDuePolicy.normalizeMeaningKey(word.meaning)
    if (targetKey.isEmpty()) return null

    val distractors = bankByKey.entries
        .asSequence()
        .filter { it.key != targetKey }
        .map { it.key to it.value }
        .toList()
        .shuffled(random)
        .take(3)
    if (distractors.size < 3) return null

    val optionPairs = (distractors + (targetKey to word.meaning)).shuffled(random)
    val correctIndex = optionPairs.indexOfFirst { it.first == targetKey }
    if (correctIndex < 0) return null

    return QuizQuestion(
        word = word,
        options = optionPairs.map { it.second },
        correctIndex = correctIndex,
    )
}
