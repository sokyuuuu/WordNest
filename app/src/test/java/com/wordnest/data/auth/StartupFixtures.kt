package com.wordnest.data.auth

import com.wordnest.data.local.AppDatabase
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.Setting
import com.wordnest.data.local.entity.StudyHistory
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import com.wordnest.data.repository.ImportIntent
import com.wordnest.data.repository.ImportPlan
import com.wordnest.data.repository.ImportResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

/** No real tokens or account details; distinct ownership is intentional in these fixtures. */
internal object StartupFixtures {
    const val A = "startup-account-A"
    const val B = "startup-account-B"
    const val ANONYMOUS = "observed-anonymous-source"
    const val GUEST = "user_default"
    const val NOW = "2026-12-03T10:00:00Z"

    val accountA = SessionAccount(A, profile = SessionProfile(displayName = "Learner A"))
    val accountB = SessionAccount(B, profile = SessionProfile(displayName = "Learner B"))
    val anonymous = SessionAccount(ANONYMOUS, isAnonymous = true)
    const val guestUid = GUEST

    suspend fun seed(db: AppDatabase) {
        listOf(A, B, GUEST, ANONYMOUS).forEach { uid ->
            db.userDao().insertIfAbsent(
                User(
                    userId = uid,
                    email = "$uid@test.local",
                    displayName = uid,
                    createAt = NOW,
                ),
            )
        }
        db.deckDao().insertAll(
            listOf(
                Deck(deckId = "deck-a", userId = A, nameDeck = "IELTS", createAt = NOW, updatedAt = NOW),
                Deck(deckId = "deck-b", userId = B, nameDeck = "IELTS", createAt = NOW, updatedAt = NOW),
                Deck(deckId = "deck-guest", userId = GUEST, nameDeck = "ielts", createAt = NOW, updatedAt = NOW),
                Deck(deckId = "deck-anon", userId = ANONYMOUS, nameDeck = "Anonymous Deck", createAt = NOW, updatedAt = NOW),
            ),
        )
        db.wordDao().insertAll(
            listOf(
                Word(wordId = "word-guest", deckId = "deck-guest", term = "bird", meaning = "chim", createAt = NOW, updatedAt = NOW),
                Word(wordId = "word-anon", deckId = "deck-anon", term = "nest", meaning = "tổ", createAt = NOW, updatedAt = NOW),
            ),
        )
        db.studyHistoryDao().record(
            StudyHistory(
                entryId = "history-guest",
                wordId = "word-guest",
                result = "correct",
                mode = "flashcard",
                createdAt = NOW,
            ),
        )
        db.settingDao().upsert(Setting(userId = GUEST, darkMode = true, updatedAt = NOW))
    }

    /** Fixture mở rộng gồm đầy đủ tiến độ SRS 006 (easeFactor), lịch sử học và bản ghi xóa mềm (tombstone). */
    suspend fun seedWithSrsAndTombstones(db: AppDatabase) {
        seed(db)
        db.deckDao().insert(
            Deck(
                deckId = "deck-guest-deleted",
                userId = GUEST,
                nameDeck = "Tổ đã xóa",
                createAt = NOW,
                updatedAt = NOW,
                deleted = true,
            ),
        )
        db.wordDao().insertAll(
            listOf(
                Word(
                    wordId = "word-guest-srs",
                    deckId = "deck-guest",
                    term = "feather",
                    meaning = "lông vũ",
                    phonetic = "/ˈfeð.ər/",
                    example = "Light as a feather.",
                    note = "SRS 006",
                    status = "bird",
                    correctStreak = 5,
                    wrongCount = 1,
                    intervalDays = 30,
                    nextReviewAt = "2027-01-02",
                    lastReviewedAt = "2026-12-03T09:00:00Z",
                    createAt = "2026-11-01T00:00:00Z",
                    updatedAt = "2026-12-03T09:00:00Z",
                    deleted = false,
                    easeFactor = 2.65,
                ),
                Word(
                    wordId = "word-guest-deleted",
                    deckId = "deck-guest-deleted",
                    term = "wing",
                    meaning = "cánh",
                    status = "chick",
                    correctStreak = 2,
                    wrongCount = 0,
                    intervalDays = 6,
                    nextReviewAt = "2026-12-09",
                    lastReviewedAt = "2026-12-03T08:00:00Z",
                    createAt = "2026-11-02T00:00:00Z",
                    updatedAt = "2026-12-03T08:30:00Z",
                    deleted = true,
                    easeFactor = 2.4,
                ),
            ),
        )
        db.studyHistoryDao().record(
            StudyHistory(
                entryId = "history-guest-srs",
                wordId = "word-guest-srs",
                result = "correct",
                mode = "type_in",
                createdAt = "2026-12-02T15:00:00Z",
            ),
        )
    }
}

internal class InMemoryGuestImportDecisionStore : GuestImportDecisionStore {
    private val anonymousSources = mutableSetOf<String>()
    private val keptSeparateByTarget = mutableMapOf<String, MutableSet<String>>()
    private val intentsByTarget = mutableMapOf<String, ImportIntent>()

    override suspend fun observedAnonymousUids(): Set<String> = anonymousSources.toSet()
    override suspend fun rememberObservedAnonymousUid(uid: String) { anonymousSources += uid }
    override suspend fun keptSeparateSources(targetUid: String): Set<String> =
        keptSeparateByTarget[targetUid]?.toSet().orEmpty()
    override suspend fun keepSeparate(targetUid: String, sourceUids: Set<String>) {
        keptSeparateByTarget.getOrPut(targetUid) { mutableSetOf() } += sourceUids
    }
    override suspend fun pendingIntent(targetUid: String): ImportIntent? = intentsByTarget[targetUid]
    override suspend fun saveIntent(intent: ImportIntent) { intentsByTarget[intent.targetUid] = intent }
    override suspend fun clearIntent(targetUid: String) { intentsByTarget.remove(targetUid) }
}

internal class StartupTestAuth : SessionAuthSource {
    override val identity = MutableStateFlow(RawAuthIdentity())
    private var account: SessionAccount? = null
    val results = Channel<SessionAccount>(Channel.UNLIMITED)
    var exchanges = 0
    fun observe(value: SessionAccount?) {
        account = value
        identity.value = RawAuthIdentity(initialized = true, account = value)
    }
    override fun currentAccount() = account
    override suspend fun authenticate(provider: AuthProvider, token: String, stillValid: () -> Boolean): SessionAccount {
        check(stillValid())
        exchanges++
        return withContext(NonCancellable) { results.receive().also(::observe) }
    }
    override fun signOutIfCurrent(expectedUid: String?) {
        if (account?.uid == expectedUid) observe(null)
    }
}

internal class StartupTestLocal : SessionLocalData {
    var ensures = 0
    var waitForEnsure: CompletableDeferred<Unit>? = null
    override suspend fun ensureAccount(account: SessionAccount) { ensures++; waitForEnsure?.await() }
    override suspend fun prepare(targetUid: String, sourceUids: Set<String>): ImportPlan? = null
    override suspend fun apply(plan: ImportPlan, isLeaseValid: () -> Boolean): ImportResult = ImportResult.Committed
    override suspend fun recover(intent: ImportIntent, isLeaseValid: () -> Boolean): ImportResult = ImportResult.AlreadyApplied
}

internal class StartupTestDecisions : GuestImportDecisionStore {
    val anonymousSources = mutableSetOf<String>()
    override suspend fun observedAnonymousUids(): Set<String> = anonymousSources.toSet()
    override suspend fun rememberObservedAnonymousUid(uid: String) { anonymousSources += uid }
    override suspend fun keptSeparateSources(targetUid: String): Set<String> = emptySet()
    override suspend fun keepSeparate(targetUid: String, sourceUids: Set<String>) = Unit
    override suspend fun pendingIntent(targetUid: String): ImportIntent? = null
    override suspend fun saveIntent(intent: ImportIntent) = Unit
    override suspend fun clearIntent(targetUid: String) = Unit
}
