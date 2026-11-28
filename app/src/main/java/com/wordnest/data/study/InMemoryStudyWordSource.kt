package com.wordnest.data.study

import com.wordnest.util.WordStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * In-memory implementation of StudyWordSource for guest mode (local-only).
 * Uses a hardcoded list of words for testing.
 */
class InMemoryStudyWordSource : StudyWordSource {

    private val _words = MutableStateFlow<List<StudyWord>>(generateMockWords())
    override val wordsFlow: Flow<List<StudyWord>> = _words

    override fun words(): List<StudyWord> = _words.value

    override fun save(word: StudyWord) {
        // Update in memory
        val current = _words.value.toMutableList()
        val index = current.indexOfFirst { it.id == word.id }
        if (index >= 0) {
            current[index] = word
        } else {
            current.add(0, word)
        }
        _words.value = current
    }

    override suspend fun pullAll(): List<StudyWord> = _words.value

    override suspend fun push(word: StudyWord) {
        save(word)
    }

    override suspend fun pushAll(words: List<StudyWord>) {
        words.forEach { save(it) }
    }

    private fun generateMockWords(): List<StudyWord> {
        return listOf(
            StudyWord(id = "1", term = "Hello", meaning = "Xin chào", phonetic = "/həˈloʊ/", status = WordStatus.EGG),
            StudyWord(id = "2", term = "World", meaning = "Thế giới", phonetic = "/wɜːrld/", status = WordStatus.EGG),
            StudyWord(id = "3", term = "Study", meaning = "Học tập", phonetic = "/ˈstʌdi/", status = WordStatus.CHICK),
            StudyWord(id = "4", term = "Learn", meaning = "Học", phonetic = "/lɜːrn/", status = WordStatus.CHICK),
            StudyWord(id = "5", term = "Practice", meaning = "Thực hành", phonetic = "/ˈpræktɪs/", status = WordStatus.BIRD),
            StudyWord(id = "6", term = "Review", meaning = "Ôn tập", phonetic = "/rɪˈvjuː/", status = WordStatus.EGG),
            StudyWord(id = "7", term = "Memory", meaning = "Bộ nhớ", phonetic = "/ˈmeməri/", status = WordStatus.CHICK),
            StudyWord(id = "8", term = "Vocabulary", meaning = "Từ vựng", phonetic = "/voʊˈkæbjəleri/", status = WordStatus.BIRD),
            StudyWord(id = "9", term = "Grammar", meaning = "Ngữ pháp", phonetic = "/ˈɡræmər/", status = WordStatus.EGG),
            StudyWord(id = "10", term = "Sentence", meaning = "Câu", phonetic = "/ˈsentəns/", status = WordStatus.CHICK),
        )
    }
}