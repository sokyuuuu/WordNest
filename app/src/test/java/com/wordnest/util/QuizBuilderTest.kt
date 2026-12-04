package com.wordnest.util

import com.wordnest.data.study.StudyWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Kiểm tra tạo câu hỏi trắc nghiệm (F12) theo TC12-01, TC12-04, TC12-05. */
class QuizBuilderTest {

    private fun word(id: String, term: String, meaning: String) =
        StudyWord(id = id, term = term, meaning = meaning)

    private val eightWords = listOf(
        word("w1", "airport", "Sân bay"),
        word("w2", "apple", "Quả táo"),
        word("w3", "book", "Cuốn sách"),
        word("w4", "computer", "Máy tính"),
        word("w5", "hospital", "Bệnh viện"),
        word("w6", "pen", "Cây bút"),
        word("w7", "television", "Tivi"),
        word("w8", "clock", "Đồng hồ"),
    )

    @Test
    fun fewerThanFourWords_returnsEmpty() {
        val words = eightWords.take(2)
        assertEquals(emptyList<QuizQuestion>(), buildQuizQuestions(words))
    }

    @Test
    fun eachQuestion_hasFourOptions() {
        val questions = buildQuizQuestions(eightWords, seed = 42)
        assertTrue(questions.isNotEmpty())
        questions.forEach { question ->
            assertEquals(4, question.options.size)
        }
    }

    @Test
    fun options_haveNoDuplicates() {
        val questions = buildQuizQuestions(eightWords, seed = 42)
        questions.forEach { question ->
            assertEquals(question.options.size, question.options.toSet().size)
        }
    }

    @Test
    fun correctAnswer_isMeaningPresentOnce() {
        val questions = buildQuizQuestions(eightWords, seed = 42)
        questions.forEach { question ->
            assertEquals(1, question.options.count { it == question.word.meaning })
            assertEquals(question.word.meaning, question.options[question.correctIndex])
        }
    }

    @Test
    fun duplicateMeaningsAndCaseVariants_stillProduceFourDistinctChoices() {
        val words = eightWords.take(4) + word("w9", "airfield", " SÂN BAY ")
        val questions = buildQuizQuestions(words, seed = 42)

        assertEquals(words.size, questions.size)
        questions.forEach { question ->
            assertEquals(4, question.options.size)
            assertEquals(4, question.options.map { it.trim().lowercase() }.toSet().size)
            assertEquals(question.word.meaning, question.options[question.correctIndex])
        }
    }

    @Test
    fun fewerThanFourDistinctMeanings_returnsEmptyEvenWithFourWords() {
        val words = eightWords.take(3) + word("w9", "airfield", "Sân bay")

        assertTrue(buildQuizQuestions(words, seed = 42).isEmpty())
    }

    @Test
    fun distractors_areMeaningsOfOtherWords() {
        val questions = buildQuizQuestions(eightWords, seed = 42)
        val allMeanings = eightWords.map { it.meaning }
        questions.forEach { question ->
            question.options.forEach { option ->
                assertTrue(option in allMeanings)
            }
        }
    }

    @Test
    fun everyWordGetsAQuestion() {
        val questions = buildQuizQuestions(eightWords, seed = 42)
        assertEquals(eightWords.size, questions.size)
        assertEquals(eightWords.map { it.id }.toSet(), questions.map { it.word.id }.toSet())
    }

    @Test
    fun sameSeed_producesSameQuestions() {
        assertEquals(
            buildQuizQuestions(eightWords, seed = 7),
            buildQuizQuestions(eightWords, seed = 7),
        )
    }

    @Test
    fun singleTargetWithFourDistinctAnswerBankMeanings_buildsOneValidQuestion() {
        val bank = listOf(
            word("due1", "harbor", "bến cảng"),
            word("fut1", "lighthouse", "ngọn hải đăng"),
            word("fut2", "compass", "la bàn"),
            word("fut3", "voyage", "hải trình"),
        )
        val targets = listOf(bank.first())

        val questions = buildQuizQuestions(targets = targets, answerBank = bank, seed = 101L)
        assertEquals(1, questions.size)
        val q = questions.single()
        assertEquals("due1", q.word.id)
        assertEquals(4, q.options.size)
        assertEquals("bến cảng", q.options[q.correctIndex])
        val normalizedKeys = q.options.map { com.wordnest.data.study.SrsDuePolicy.normalizeMeaningKey(it) }
        assertEquals(4, normalizedKeys.toSet().size)
        val correctKey = com.wordnest.data.study.SrsDuePolicy.normalizeMeaningKey(q.word.meaning)
        assertEquals(1, normalizedKeys.count { it == correctKey })
    }

    @Test
    fun duplicateNormalizedMeaningsInBank_neverProducesDuplicateOptionsOrCorrectAsDistractor() {
        val bank = listOf(
            word("w1", "apple", "Quả táo"),
            word("w2", "green apple", "  quả   táo "),
            word("w3", "red apple", "QUẢ TÁO"),
            word("w4", "airport", "Sân bay"),
            word("w5", "book", "Cuốn sách"),
            word("w6", "clock", "Đồng hồ"),
        )
        val questions = buildQuizQuestions(targets = listOf(bank[1]), answerBank = bank, seed = 99L)
        assertEquals(1, questions.size)
        val q = questions.single()
        assertEquals(4, q.options.size)
        // Đáp án đúng giữ nguyên nhãn gốc của target và xuất hiện đúng 1 lần theo meaningKey
        assertEquals("  quả   táo ", q.options[q.correctIndex])
        val normalized = q.options.map { com.wordnest.data.study.SrsDuePolicy.normalizeMeaningKey(it) }
        assertEquals(4, normalized.toSet().size)
        assertEquals(1, normalized.count { it == "quả táo" })
    }

    @Test
    fun fourWordsWithFewerThanFourDistinctNormalizedMeanings_returnsEmpty() {
        val dupBank = listOf(
            word("w1", "apple", "Quả táo"),
            word("w2", "green apple", " quả  táo "),
            word("w3", "red apple", "QUẢ TÁO"),
            word("w4", "airport", "Sân bay"),
        )
        assertEquals(emptyList<QuizQuestion>(), buildQuizQuestions(targets = dupBank.take(1), answerBank = dupBank, seed = 1L))
    }

    @Test
    fun vietnameseDiacritics_maAndMaAreDistinctOptions() {
        val diacriticBank = listOf(
            word("w1", "ghost", "ma"),
            word("w2", "cheek", "má"),
            word("w3", "but", "mà"),
            word("w4", "tomb", "mả"),
        )
        val questions = buildQuizQuestions(targets = diacriticBank.take(1), answerBank = diacriticBank, seed = 77L)
        assertEquals(1, questions.size)
        val q = questions.single()
        assertEquals(setOf("ma", "má", "mà", "mả"), q.options.toSet())
        assertEquals("ma", q.options[q.correctIndex])
    }

    @Test
    fun blankTermOrMeaningTarget_returnsEmptyAndNeverCreatesBlankOption() {
        val bankWithValid = eightWords
        val blankTerm = listOf(word("bad1", "   ", "Sân bay"))
        val blankMeaning = listOf(word("bad2", "sky", "   "))
        assertEquals(emptyList<QuizQuestion>(), buildQuizQuestions(targets = blankTerm, answerBank = bankWithValid, seed = 1L))
        assertEquals(emptyList<QuizQuestion>(), buildQuizQuestions(targets = blankMeaning, answerBank = bankWithValid, seed = 1L))
    }

    @Test
    fun singleQuestionRebuild_usesOnlyProvidedDeckBankAndSeed() {
        val bank = listOf(
            word("d1", "harbor", "bến cảng"),
            word("d2", "lighthouse", "ngọn hải đăng"),
            word("d3", "compass", "la bàn"),
            word("d4", "voyage", "hải trình"),
            word("d5", "sail", "cánh buồm"),
        )
        val q1 = buildQuizQuestion(target = bank[0], answerBank = bank, random = kotlin.random.Random(123L))
        val q2 = buildQuizQuestion(target = bank[0], answerBank = bank, random = kotlin.random.Random(123L))
        assertEquals(q1, q2)
        assertTrue(q1 != null && q1.options.size == 4)
        assertTrue(q1!!.options.all { opt -> bank.any { it.meaning == opt } })
    }
}
