package com.wordnest.data.repository

import androidx.room.withTransaction
import com.wordnest.data.auth.AuthRepository
import com.wordnest.data.auth.GuestImportDecisionStore
import com.wordnest.data.auth.strings
import com.wordnest.data.local.AppDatabase
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.Setting
import com.wordnest.data.local.entity.StudyHistory
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import com.wordnest.util.DateTimeUtil
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant

data class DeckImportRename(val deckId: String, val oldName: String, val newName: String)

data class ImportPlan(
    val targetUid: String,
    val sourceUids: Set<String>,
    val deckCount: Int,
    val wordCount: Int,
    val historyCount: Int,
    val renames: List<DeckImportRename>,
    val intent: ImportIntent,
    val hasCustomSettings: Boolean = false,
)

/** Small pre/post fingerprints allow a restart between the Room commit and marker cleanup. */
data class ImportIntent(
    val targetUid: String,
    val sourceUids: Set<String>,
    val plannedUpdatedAt: String,
    val preSourceDigest: String,
    val preTargetDigest: String,
    val postSourceDigest: String,
    val postTargetDigest: String,
    val planDigest: String,
    val renames: List<DeckImportRename>,
    val schemaVersion: Int = 1,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("schemaVersion", schemaVersion)
        put("choice", "merge")
        put("targetUid", targetUid)
        put("sourceUids", JSONArray(sourceUids.sorted()))
        put("plannedUpdatedAt", plannedUpdatedAt)
        put("preSourceDigest", preSourceDigest)
        put("preTargetDigest", preTargetDigest)
        put("postSourceDigest", postSourceDigest)
        put("postTargetDigest", postTargetDigest)
        put("planDigest", planDigest)
        put("renames", JSONArray().apply {
            renames.forEach { put(JSONArray(listOf(it.deckId, it.oldName, it.newName))) }
        })
    }

    companion object {
        fun fromJson(json: JSONObject): ImportIntent {
            require(json.getInt("schemaVersion") == 1 && json.getString("choice") == "merge")
            val renamesJson = json.getJSONArray("renames")
            return ImportIntent(
                targetUid = json.getString("targetUid"),
                sourceUids = json.getJSONArray("sourceUids").strings().toSet(),
                plannedUpdatedAt = json.getString("plannedUpdatedAt"),
                preSourceDigest = json.getString("preSourceDigest"),
                preTargetDigest = json.getString("preTargetDigest"),
                postSourceDigest = json.getString("postSourceDigest"),
                postTargetDigest = json.getString("postTargetDigest"),
                planDigest = json.getString("planDigest"),
                renames = (0 until renamesJson.length()).map { index ->
                    renamesJson.getJSONArray(index).let {
                        DeckImportRename(it.getString(0), it.getString(1), it.getString(2))
                    }
                },
            )
        }
    }
}

sealed interface ImportResult {
    data object Committed : ImportResult
    data object AlreadyApplied : ImportResult
    data object PlanChanged : ImportResult
    data object RecoveryRequired : ImportResult
    data object UserChanged : ImportResult
    data class Failed(val cause: Throwable) : ImportResult
}

/** Transfers ownership locally only, after the coordinator has persisted explicit consent. */
class GuestDataImportRepository(
    private val database: AppDatabase,
    private val decisions: GuestImportDecisionStore,
    private val nowProvider: () -> String = DateTimeUtil::nowIso,
) {
    suspend fun ensureAccount(uid: String, displayName: String? = null, email: String? = null) {
        require(uid.isNotBlank())
        database.withTransaction {
            if (database.userDao().getById(uid) == null) {
                val availableEmail = email?.takeIf { it.isNotBlank() && database.userDao().getByEmail(it) == null }
                val localEmail = availableEmail ?: "${uid.toByteArray().joinToString("") { "%02x".format(it) }}@account.wordnest.local"
                database.userDao().insertIfAbsent(
                    User(userId = uid, email = localEmail, displayName = displayName, createAt = nowProvider()),
                )
                check(database.userDao().getById(uid) != null) { "Không thể chuẩn bị dữ liệu tài khoản." }
            }
        }
    }

    suspend fun prepare(targetUid: String, sourceUids: Set<String>): ImportPlan? {
        validateSources(targetUid, sourceUids)
        return database.withTransaction {
            val payloadSources = sourceUids.filterTo(sortedSetOf()) { snapshot(setOf(it)).hasPayload() }
            if (payloadSources.isEmpty()) null
            else buildPlan(targetUid, payloadSources, nowProvider())
        }
    }

    suspend fun apply(plan: ImportPlan, isLeaseValid: () -> Boolean): ImportResult =
        applyIntent(plan.intent, isLeaseValid, recovering = false)

    suspend fun recover(intent: ImportIntent, isLeaseValid: () -> Boolean): ImportResult =
        applyIntent(intent, isLeaseValid, recovering = true)

    private suspend fun applyIntent(
        intent: ImportIntent,
        isLeaseValid: () -> Boolean,
        recovering: Boolean,
    ): ImportResult {
        if (!isLeaseValid()) return ImportResult.UserChanged
        return try {
            require(intent.sourceUids.isNotEmpty())
            validateSources(intent.targetUid, intent.sourceUids)
            if (decisions.pendingIntent(intent.targetUid) != intent) return ImportResult.RecoveryRequired
            database.withTransaction {
                checkLease(isLeaseValid)
                val source = snapshot(intent.sourceUids)
                val target = snapshot(setOf(intent.targetUid))
                val sourceDigest = source.digest(intent.sourceUids)
                val targetDigest = target.digest(setOf(intent.targetUid))
                if (sourceDigest == intent.postSourceDigest && targetDigest == intent.postTargetDigest) {
                    checkLease(isLeaseValid)
                    return@withTransaction ImportResult.AlreadyApplied
                }
                if (sourceDigest != intent.preSourceDigest || targetDigest != intent.preTargetDigest) {
                    return@withTransaction if (recovering) ImportResult.RecoveryRequired else ImportResult.PlanChanged
                }
                // Rebuild the exact preview rather than replaying an unverified rename list or marker.
                val verified = buildPlan(intent.targetUid, intent.sourceUids, intent.plannedUpdatedAt)
                if (verified.intent != intent) return@withTransaction ImportResult.RecoveryRequired
                if (database.userDao().getById(intent.targetUid) == null) {
                    return@withTransaction ImportResult.RecoveryRequired
                }
                checkLease(isLeaseValid)
                val post = expectedTarget(source, target, intent.targetUid, intent.plannedUpdatedAt, intent.renames)
                val sourceDeckIds = source.decks.mapTo(mutableSetOf(), Deck::deckId)
                post.decks.filter { it.deckId in sourceDeckIds }.forEach { deck ->
                    // UPDATE, not REPLACE: preserve child words, history and FK relationships.
                    database.deckDao().update(deck)
                    checkLease(isLeaseValid)
                }
                intent.sourceUids.forEach { database.settingDao().deleteByUserId(it) }
                post.settings.singleOrNull()?.let { database.settingDao().upsert(it) }
                checkLease(isLeaseValid)
                check(snapshot(intent.sourceUids).digest(intent.sourceUids) == intent.postSourceDigest)
                check(snapshot(setOf(intent.targetUid)).digest(setOf(intent.targetUid)) == intent.postTargetDigest)
                checkLease(isLeaseValid)
                ImportResult.Committed
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: LeaseExpired) {
            ImportResult.UserChanged
        } catch (failure: Exception) {
            ImportResult.Failed(failure)
        }
    }

    private suspend fun validateSources(targetUid: String, sourceUids: Set<String>) {
        require(targetUid.isNotBlank() && targetUid !in sourceUids)
        val allowed = decisions.observedAnonymousUids() + AuthRepository.DEFAULT_USER_ID
        require(sourceUids.all { it in allowed }) {
            "Nguồn dữ liệu cũ chưa được xác nhận."
        }
    }

    private suspend fun buildPlan(targetUid: String, sourceUids: Set<String>, updatedAt: String): ImportPlan {
        val source = snapshot(sourceUids)
        val target = snapshot(setOf(targetUid))
        val names = target.decks.filterNot(Deck::deleted).mapTo(mutableListOf()) { it.nameDeck.trim() }
        val renames = mutableListOf<DeckImportRename>()
        source.decks.sortedBy(Deck::deckId).forEach { deck ->
            if (!deck.deleted) {
                var name = deck.nameDeck
                if (names.any { it.equals(name.trim(), ignoreCase = true) }) {
                    var suffixIndex = 1
                    do {
                        val suffix = if (suffixIndex == 1) " (từ thiết bị)" else " (từ thiết bị $suffixIndex)"
                        name = deck.nameDeck.trim().take(100 - suffix.length).trimEnd() + suffix
                        suffixIndex++
                    } while (names.any { it.equals(name.trim(), ignoreCase = true) })
                    renames += DeckImportRename(deck.deckId, deck.nameDeck, name)
                }
                names += name.trim()
            }
        }
        val post = expectedTarget(source, target, targetUid, updatedAt, renames)
        val preSource = source.digest(sourceUids)
        val preTarget = target.digest(setOf(targetUid))
        val postSource = Payload().digest(sourceUids)
        val postTarget = post.digest(setOf(targetUid))
        val digest = sha256(JSONArray(listOf(
            targetUid, JSONArray(sourceUids.sorted()), updatedAt,
            preSource, preTarget, postSource, postTarget,
            JSONArray(renames.map { listOf(it.deckId, it.oldName, it.newName) }),
        )).toString())
        return ImportPlan(
            targetUid = targetUid,
            sourceUids = sourceUids,
            deckCount = source.decks.size,
            wordCount = source.words.size,
            historyCount = source.history.size,
            renames = renames,
            intent = ImportIntent(targetUid, sourceUids, updatedAt, preSource, preTarget, postSource, postTarget, digest, renames),
            hasCustomSettings = source.settings.any { !it.isSyntheticDefault() },
        )
    }

    private fun expectedTarget(
        source: Payload,
        target: Payload,
        targetUid: String,
        updatedAt: String,
        renames: List<DeckImportRename>,
    ): Payload {
        val names = renames.associate { it.deckId to it.newName }
        val existingSetting = target.settings.singleOrNull()
        // Stable ordering resolves equal source timestamps; an equal target timestamp always wins.
        var winner = existingSetting
        source.settings.sortedBy(Setting::userId).forEach { candidate ->
            if (winner == null || isNewer(candidate.updatedAt, winner!!.updatedAt)) winner = candidate
        }
        val setting = winner?.let {
            it.copy(userId = targetUid, settingId = existingSetting?.settingId ?: it.settingId)
        }
        return Payload(
            decks = target.decks + source.decks.map {
                it.copy(userId = targetUid, nameDeck = names[it.deckId] ?: it.nameDeck, updatedAt = updatedAt)
            },
            words = target.words + source.words,
            history = target.history + source.history,
            settings = listOfNotNull(setting),
        )
    }

    private suspend fun snapshot(uids: Set<String>): Payload {
        val decks = mutableListOf<Deck>()
        val words = mutableListOf<Word>()
        val history = mutableListOf<StudyHistory>()
        val settings = mutableListOf<Setting>()
        uids.sorted().forEach { uid ->
            decks += database.deckDao().getAllDecksByUser(uid)
            words += database.wordDao().getAllWordsByUser(uid)
            history += database.studyHistoryDao().getAllHistoryByUser(uid)
            database.settingDao().getByUserId(uid)?.let { settings += it }
        }
        return Payload(decks, words, history, settings)
    }

    private fun checkLease(isLeaseValid: () -> Boolean) {
        if (!isLeaseValid()) throw LeaseExpired()
    }

    private class LeaseExpired : RuntimeException()

    private data class Payload(
        val decks: List<Deck> = emptyList(),
        val words: List<Word> = emptyList(),
        val history: List<StudyHistory> = emptyList(),
        val settings: List<Setting> = emptyList(),
    ) {
        fun hasPayload(): Boolean = decks.isNotEmpty() || words.isNotEmpty() || history.isNotEmpty() ||
            settings.any { !it.isSyntheticDefault() }

        fun digest(uids: Set<String>): String {
            // Explicit, ordered arrays preserve nulls and field boundaries in the fingerprint.
            val canonical = JSONArray().apply {
                put(JSONArray(uids.sorted()))
                put(JSONArray().apply {
                    decks.sortedBy(Deck::deckId).forEach { d -> put(row(
                        d.deckId, d.userId, d.nameDeck, d.description, d.createAt,
                        d.icon, d.color, d.updatedAt, d.deleted,
                    )) }
                })
                put(JSONArray().apply {
                    words.sortedBy(Word::wordId).forEach { w -> put(row(
                        w.wordId, w.deckId, w.term, w.meaning, w.phonetic, w.example, w.note,
                        w.status, w.correctStreak, w.wrongCount, w.intervalDays,
                        w.nextReviewAt, w.lastReviewedAt, w.createAt, w.updatedAt, w.deleted,
                        w.easeFactor,
                    )) }
                })
                put(JSONArray().apply {
                    history.sortedBy(StudyHistory::entryId).forEach { h -> put(row(
                        h.entryId, h.wordId, h.result, h.mode, h.createdAt,
                    )) }
                })
                put(JSONArray().apply {
                    settings.sortedBy(Setting::userId).forEach { s -> put(row(
                        s.settingId, s.userId, s.reminderEnable, s.reminderTime,
                        s.darkMode, s.ttsEnable, s.autoSuggestEnabled, s.updatedAt,
                    )) }
                })
            }
            return sha256(canonical.toString())
        }
    }

    companion object {
        private fun isNewer(candidate: String, existing: String): Boolean {
            val candidateTime = runCatching { Instant.parse(candidate) }.getOrNull()
            val existingTime = runCatching { Instant.parse(existing) }.getOrNull()
            return if (candidateTime != null && existingTime != null) candidateTime > existingTime
            else candidate > existing
        }
        private fun row(vararg values: Any?): JSONArray = JSONArray().apply {
            values.forEach { put(it ?: JSONObject.NULL) }
        }
        private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        private fun Setting.isSyntheticDefault(): Boolean =
            updatedAt == "2026-01-01T00:00:00Z" && !darkMode && ttsEnable && autoSuggestEnabled &&
                (reminderTime == null || reminderTime == "20:00")
    }
}
