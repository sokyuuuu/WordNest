package com.wordnest.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.wordnest.data.firestore.FirestoreRepository
import com.google.firebase.auth.FirebaseAuth
import com.wordnest.data.firestore.Card
import com.wordnest.data.firestore.Deck
import com.wordnest.data.firestore.FirestoreStudyWordSource
import com.wordnest.data.study.InMemoryStudyWordSource
import com.wordnest.data.study.StudyWord
import com.wordnest.data.study.StudyWordSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * ViewModel quản lý danh sách Deck (FB3).
 * - Nếu user chưa login: dùng dữ liệu mẫu (InMemory) — chế độ khách.
 * - Nếu user đã login: đọc/ghi Firestore real-time (deckStream).
 * - Cung cấp API: createDeck, deleteDeck, syncLocalToCloud (khi đăng nhập lần đầu).
 */
class DeckViewModel(application: Application) : AndroidViewModel(application) {

    private val repo = FirestoreRepository(application)

    // Guest-mode data (local-only)
    private val localDecks = mutableListOf<Deck>(
        Deck(id = "local-1", name = "Tổ trình IELTS", description = "500 từ vựng phổ biến", cardCount = 500),
        Deck(id = "local-2", name = "Từ vựng TOEIC", description = "600 từ vựng cần nhớ", cardCount = 600),
        Deck(id = "local-3", name = "Tiếng Anh giao tiếp", description = "300 câu hàng ngày", cardCount = 300),
    )

    // StateFlow cho UI: danh sách deck
    private val _decks = MutableStateFlow<List<Deck>>(localDecks)
    val decks: StateFlow<List<Deck>> = _decks

    // Loading state
    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    // Error message
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    // Kiểm tra login
    val isLoggedIn: Boolean
        get() = FirestoreRepository.isLoggedIn(getApplication())

    private var decksJob: Job? = null

    private val authListener = FirebaseAuth.AuthStateListener { auth ->
        if (auth.currentUser != null) observeDecks()
    }

    init {
        if (isLoggedIn) {
            observeDecks()
        }
        FirebaseAuth.getInstance().addAuthStateListener(authListener)
    }

    override fun onCleared() {
        FirebaseAuth.getInstance().removeAuthStateListener(authListener)
        decksJob?.cancel()
        super.onCleared()
    }

    /** Quan sát deck real-time từ Firestore. */
    private fun observeDecks() {
        decksJob?.cancel()
        decksJob = viewModelScope.launch {
            _isLoading.value = true
            try {
                repo.deckStream()
                    .retryWhen { cause, attempt ->
                        _error.value = "Lỗi tải deck: ${cause.message}"
                        delay(3_000)
                        attempt < 5
                    }
                    .collect { deckList ->
                        _decks.value = deckList
                        _isLoading.value = false
                        _error.value = null
                    }
            } catch (e: Exception) {
                _error.value = "Lỗi tải deck: ${e.message}"
                _isLoading.value = false
                // Fallback về local
                _decks.value = localDecks
            }
        }
    }

    /** Tạo deck mới (local hoặc cloud). */
    fun createDeck(name: String, description: String = "") = viewModelScope.launch {
        _isLoading.value = true
        _error.value = null
        try {
            if (isLoggedIn) {
                repo.createDeck(name, description)
                // deckStream sẽ tự cập nhật _decks
            } else {
                val newDeck = Deck(name = name, description = description)
                localDecks.add(0, newDeck)
                _decks.value = localDecks.toList()
            }
        } catch (e: Exception) {
            _error.value = "Tạo deck thất bại: ${e.message}"
        } finally {
            _isLoading.value = false
        }
    }

    /** Xoá deck (local hoặc cloud). */
    fun deleteDeck(deck: Deck) = viewModelScope.launch {
        _isLoading.value = true
        _error.value = null
        try {
            if (isLoggedIn && deck.id != null) {
                repo.deleteDeck(deck.id!!)
                // deckStream tự cập nhật
            } else {
                localDecks.removeAll { it.id == deck.id }
                _decks.value = localDecks.toList()
            }
        } catch (e: Exception) {
            _error.value = "Xoá deck thất bại: ${e.message}"
        } finally {
            _isLoading.value = false
        }
    }

    /** Thêm 1 thẻ vào tủ (chỉ khi đã đăng nhập). Gọi onSuccess khi lưu xong. */
    fun addCard(
        deckId: String,
        term: String,
        meaning: String,
        phonetic: String?,
        onSuccess: () -> Unit,
    ) = viewModelScope.launch {
        if (!isLoggedIn) {
            _error.value = "Đăng nhập để thêm thẻ vào tủ."
            return@launch
        }
        _isLoading.value = true
        _error.value = null
        try {
            repo.addCards(
                deckId,
                listOf(Card(deckId = deckId, term = term, meaning = meaning, phonetic = phonetic?.ifBlank { null })),
            )
            onSuccess()
        } catch (e: Exception) {
            _error.value = "Thêm thẻ thất bại: ${e.message}"
        } finally {
            _isLoading.value = false
        }
    }

    /** Đồng bộ toàn bộ dữ liệu local (InMemoryStudyWordSource) lên Firestore cho deck chỉ định.
     * Gọi khi user vừa đăng nhập lần đầu để đẩy dữ liệu cũ lên mây. */
    fun syncLocalToCloud(deckId: String, words: List<StudyWord>) = viewModelScope.launch {
        if (!isLoggedIn) return@launch
        _isLoading.value = true
        _error.value = null
        try {
            repo.syncLocalToCloud(deckId, words)
        } catch (e: Exception) {
            _error.value = "Đồng bộ thất bại: ${e.message}"
        } finally {
            _isLoading.value = false
        }
    }

    /** Lấy StudyWordSource cho 1 deck — dùng cho StudyViewModel.
     * Trả về FirestoreStudyWordSource nếu login, ngược lại InMemoryStudyWordSource. */
    fun getStudyWordSource(deckId: String): StudyWordSource {
        return if (isLoggedIn) {
            FirestoreStudyWordSource(repo, deckId)
        } else {
            InMemoryStudyWordSource()
        }
    }
}