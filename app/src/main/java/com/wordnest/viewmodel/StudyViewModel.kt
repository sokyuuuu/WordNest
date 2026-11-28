package com.wordnest.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.wordnest.data.study.InMemoryStudyWordSource
import com.wordnest.data.study.StudyWord
import com.wordnest.data.study.StudyWordSource
import com.wordnest.util.QuizQuestion
import com.wordnest.util.StudyProgression
import com.wordnest.util.TypedAnswer
import com.wordnest.util.buildQuizQuestions
import com.wordnest.util.calculateEggDay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.LocalDate

enum class StudyMode {
    FLASHCARD,
    FLASHCARD_RESULT,
    QUIZ,
    QUIZ_RESULT,
    TYPE_IN,
    STATISTICS,
}

data class StudyResult(
    val title: String,
    val correctCount: Int,
    val totalCount: Int,
    val wrongWords: List<StudyWord>,
)

class StudyViewModel(
    application: Application,
    private var source: StudyWordSource = InMemoryStudyWordSource(),
) : AndroidViewModel(application) {

    /** Words flow from the source. */
    private val _words = MutableStateFlow<List<StudyWord>>(source.words())
    val words: StateFlow<List<StudyWord>> = _words

    // State for study sessions
    private val _mode = MutableStateFlow<StudyMode>(StudyMode.FLASHCARD)
    val mode: StateFlow<StudyMode> = _mode

    private val _cardIndex = MutableStateFlow(0)
    val cardIndex: StateFlow<Int> = _cardIndex

    private val _isFlipped = MutableStateFlow(false)
    val isFlipped: StateFlow<Boolean> = _isFlipped

    private val _knownCount = MutableStateFlow(0)
    val knownCount: StateFlow<Int> = _knownCount

    private val _sessionSize = MutableStateFlow(10)
    val sessionSize: StateFlow<Int> = _sessionSize

    private val _quizIndex = MutableStateFlow(0)
    val quizIndex: StateFlow<Int> = _quizIndex

    private val _quizSelected = MutableStateFlow<String?>(null)
    val quizSelected: StateFlow<String?> = _quizSelected

    private val _typeIndex = MutableStateFlow(0)
    val typeIndex: StateFlow<Int> = _typeIndex

    private val _typeTypedCorrect = MutableStateFlow(false)
    val typeTypedCorrect: StateFlow<Boolean> = _typeTypedCorrect

    private val _result: MutableStateFlow<StudyResult?> = MutableStateFlow(null)
    val result: StateFlow<StudyResult?> = _result

    init {
        loadWords()
    }

    private fun loadWords() {
        viewModelScope.launch {
            _words.value = source.pullAll()
        }
    }

    /** Update the source (used when switching to Firestore source after login). */
    fun updateSource(newSource: StudyWordSource) {
        source = newSource
        loadWords()
    }

    // ===== Flashcard actions =====

    val currentCard: StudyWord?
        get() = words.value.getOrNull(_cardIndex.value)

    fun flipCard() {
        _isFlipped.value = !_isFlipped.value
    }

    fun markCard(known: Boolean) {
        val word = currentCard ?: return
        if (known) _knownCount.value += 1
        val nextIndex = _cardIndex.value + 1
        if (nextIndex >= sessionSize.value || nextIndex >= words.value.size) {
            finishSession()
        } else {
            _cardIndex.value = nextIndex
            _isFlipped.value = false
        }
    }

    private fun finishSession() {
        val total = _cardIndex.value + 1
        val correct = _knownCount.value
        val wrongWords = words.value.take(total).filter { w ->
            w.status != com.wordnest.util.WordStatus.BIRD
        }
        _result.value = StudyResult(
            title = "Kết quả Flashcard",
            correctCount = correct,
            totalCount = total,
            wrongWords = wrongWords,
        )
        _mode.value = StudyMode.FLASHCARD_RESULT
    }

    fun showStatistics() {
        _mode.value = StudyMode.STATISTICS
    }

    // ===== Quiz actions =====

    private val quizQuestions by lazy {
        buildQuizQuestions(words.value)
    }

    val currentQuestion: QuizQuestion?
        get() = quizQuestions.getOrNull(_quizIndex.value)

    val quizTotal: Int
        get() = minOf(sessionSize.value, quizQuestions.size)

    fun showStatisticsQuiz() {
        _mode.value = StudyMode.STATISTICS
    }

    fun answerQuestion(answer: String) {
        val q = currentQuestion ?: return
        val correct = q.options[q.correctIndex].compareTo(answer, ignoreCase = true) == 0
        if (correct) _knownCount.value += 1
        nextQuizQuestion()
    }

    fun nextQuizQuestion() {
        val next = _quizIndex.value + 1
        if (next >= quizTotal) {
            finishQuiz()
        } else {
            _quizIndex.value = next
            _quizSelected.value = null
        }
    }

    private fun finishQuiz() {
        val correct = _knownCount.value
        val total = quizTotal
        val wrongWords = quizQuestions.take(total).map { it.word }.filter { w ->
            w.status != com.wordnest.util.WordStatus.BIRD
        }
        _result.value = StudyResult(
            title = "Kết quả Quiz",
            correctCount = correct,
            totalCount = total,
            wrongWords = wrongWords,
        )
        _mode.value = StudyMode.QUIZ_RESULT
    }

    // ===== Type In actions =====

    val currentTypeWord: StudyWord?
        get() = words.value.getOrNull(_typeIndex.value)

    val typeTotal: Int
        get() = minOf(sessionSize.value, words.value.size)

    fun showStatisticsTypeIn() {
        _mode.value = StudyMode.STATISTICS
    }

    fun submitTyped(input: String) {
        val word = currentTypeWord ?: return
        val correct = word.term.compareTo(input.trim(), ignoreCase = true) == 0
        _typeTypedCorrect.value = correct
        if (correct) _knownCount.value += 1
    }

    fun nextTypeWord() {
        val next = _typeIndex.value + 1
        if (next >= typeTotal) {
            finishTypeIn()
        } else {
            _typeIndex.value = next
            _typeTypedCorrect.value = false
        }
    }

    private fun finishTypeIn() {
        val correct = _knownCount.value
        val total = typeTotal
        val wrongWords = words.value.take(total).filter { w ->
            w.status != com.wordnest.util.WordStatus.BIRD
        }
        _result.value = StudyResult(
            title = "Kết quả Type In",
            correctCount = correct,
            totalCount = total,
            wrongWords = wrongWords,
        )
        _mode.value = StudyMode.TYPE_IN
    }

    // ===== Navigation helpers =====

    val hasUnknownWordsToReview: Boolean
        get() = _result.value?.wrongWords?.isNotEmpty() == true

    fun reviewUnknown() {
        _knownCount.value = 0
        _cardIndex.value = 0
        _isFlipped.value = false
        _mode.value = StudyMode.FLASHCARD
    }

    val canStartQuiz: Boolean
        get() = words.value.size >= 4

    fun startQuiz() {
        _knownCount.value = 0
        _quizIndex.value = 0
        _quizSelected.value = null
        _mode.value = StudyMode.QUIZ
    }

    fun startTypeIn() {
        _knownCount.value = 0
        _typeIndex.value = 0
        _typeTypedCorrect.value = false
        _mode.value = StudyMode.TYPE_IN
    }

    fun restartFlashcard() {
        _knownCount.value = 0
        _cardIndex.value = 0
        _isFlipped.value = false
        _mode.value = StudyMode.FLASHCARD
    }

    private val studyHistory = com.wordnest.data.StudyHistoryRepository(application.applicationContext)
}