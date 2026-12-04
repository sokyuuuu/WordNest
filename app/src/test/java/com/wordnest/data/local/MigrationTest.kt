package com.wordnest.data.local

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.wordnest.data.local.entity.StudyHistory
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
class MigrationTest {

    companion object {
        private const val TEST_DB = "wordnest-migration-test.db"
    }

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = InstrumentationRegistry.getInstrumentation(),
        databaseClass = AppDatabase::class.java
    )

    @Test
    fun migrate2To3_preservesDecksWordsAndChildTables_lowercasesStatus_renamesLastReviewedAt_andCreatesStudyHistory() = runTest {
        // 1. Tạo DB v2 với dữ liệu thực (gồm User, Deck, Word chữ HOA + last_review_at, Study_Session/StudyItem, Quiz/QuizItem/QuizOption)
        helper.createDatabase(TEST_DB, 2).apply {
            execSQL(
                """
                INSERT INTO `User` (`user_id`, `email`, `password_hash`, `display_name`, `is_active`, `create_at`, `last_login_at`)
                VALUES ('u1', 'khang@wordnest.app', 'hash', 'Khang', 1, '2026-04-20T08:00:00Z', '2026-04-20T08:00:00Z')
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO `Deck` (`deck_id`, `user_id`, `name_deck`, `description`, `create_at`, `icon`, `color`)
                VALUES ('d1', 'u1', 'IELTS', 'Academic', '2026-04-20T08:00:00Z', 'globe', 'yellow')
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO `Word` (
                    `word_id`, `deck_id`, `term`, `meaning`, `phonetic`, `example`, `note`,
                    `status`, `correct_streak`, `wrong_count`, `interval_days`,
                    `next_review_at`, `last_review_at`, `create_at`
                ) VALUES
                    ('w1', 'd1', 'airport', 'sân bay', '/ˈeəpɔːt/', 'Go to the airport.', 'note-1', 'EGG', 0, 0, 0, '2026-04-20', NULL, '2026-04-20T08:01:00Z'),
                    ('w2', 'd1', 'computer', 'máy tính', '/kəmˈpjuːtər/', 'Use a computer.', NULL, 'CHICK', 3, 1, 3, '2026-04-23', '2026-04-20T09:00:00Z', '2026-04-20T08:02:00Z'),
                    ('w3', 'd1', 'clock', 'đồng hồ', '/klɒk/', NULL, NULL, 'BIRD', 7, 0, 7, '2026-04-27', '2026-04-20T10:00:00Z', '2026-04-20T08:03:00Z')
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO `study_session` (`session_id`, `deck_id`, `started_at`, `ended_at`, `known_count`, `unknown_count`)
                VALUES ('s1', 'd1', '2026-04-20T09:00:00Z', '2026-04-20T09:10:00Z', 2, 1)
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO `StudyItem` (`item_id`, `session_id`, `word_id`, `result`, `order_no`)
                VALUES ('si1', 's1', 'w2', 'KNOWN', 1)
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO `Quiz` (`quiz_id`, `deck_id`, `quiz_type`, `total_questions`, `correct_count`, `score`, `taken_at`)
                VALUES ('q1', 'd1', 'MC', 1, 1, 100.0, '2026-04-20T09:15:00Z')
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO `QuizItem` (`quiz_item_id`, `quiz_id`, `word_id`, `question_type`, `user_answer`, `is_correct`)
                VALUES ('qi1', 'q1', 'w3', 'MEANING', 'đồng hồ', 1)
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO `QuizOption` (`option_id`, `quiz_item_id`, `option_text`, `is_correct`, `order_no`)
                VALUES ('qo1', 'qi1', 'đồng hồ', 1, 1)
                """.trimIndent()
            )
            close()
        }

        // 2. Chạy MIGRATION_2_3 và xác thực schema v3 khớp 100% với app/schemas/.../3.json
        val migratedSqlite = helper.runMigrationsAndValidate(
            TEST_DB,
            3,
            true,
            DbMigrations.MIGRATION_2_3
        )

        // Kiểm tra không có vi phạm khóa ngoại sau migration
        migratedSqlite.query("PRAGMA foreign_key_check").use { cursor ->
            assertEquals("PRAGMA foreign_key_check must return 0 violations", 0, cursor.count)
        }
        // Kiểm tra bảng con tham chiếu Word vẫn còn nguyên bản ghi
        migratedSqlite.query("SELECT COUNT(*) FROM `StudyItem`").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(1, cursor.getInt(0))
        }
        migratedSqlite.query("SELECT COUNT(*) FROM `QuizItem`").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(1, cursor.getInt(0))
        }
        migratedSqlite.query("SELECT COUNT(*) FROM `QuizOption`").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(1, cursor.getInt(0))
        }
        migratedSqlite.close()

        // 3. Mở lại DB bằng Room AppDatabase v3 và kiểm chứng dữ liệu qua DAO
        val context = ApplicationProvider.getApplicationContext<Context>()
        val roomDb = Room.databaseBuilder(context, AppDatabase::class.java, TEST_DB)
            .addMigrations(*DbMigrations.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()

        try {
            val deck = roomDb.deckDao().getById("d1")
            assertNotNull(deck)
            assertEquals("IELTS", deck!!.nameDeck)
            assertEquals("Academic", deck.description)
            assertEquals(DbMigrations.DEFAULT_MIGRATED_UPDATED_AT, deck.updatedAt)
            assertFalse(deck.deleted)
            // updated_at phải parse được bằng Instant.parse theo hợp đồng Firestore
            Instant.parse(deck.updatedAt)

            val w1 = roomDb.wordDao().getById("w1")
            assertNotNull(w1)
            assertEquals("egg", w1!!.status)
            assertNull(w1.lastReviewedAt)
            assertEquals(DbMigrations.DEFAULT_MIGRATED_UPDATED_AT, w1.updatedAt)
            assertFalse(w1.deleted)
            assertEquals("note-1", w1.note)

            val w2 = roomDb.wordDao().getById("w2")
            assertNotNull(w2)
            assertEquals("chick", w2!!.status)
            assertEquals("2026-04-20T09:00:00Z", w2.lastReviewedAt)
            assertEquals(3, w2.correctStreak)
            assertEquals(1, w2.wrongCount)
            assertFalse(w2.deleted)

            val w3 = roomDb.wordDao().getById("w3")
            assertNotNull(w3)
            assertEquals("bird", w3!!.status)
            assertEquals("2026-04-20T10:00:00Z", w3.lastReviewedAt)
            assertEquals(7, w3.correctStreak)
            assertFalse(w3.deleted)

            // Bảng study_history hoạt động bình thường trên DB vừa migrate
            roomDb.studyHistoryDao().record(
                StudyHistory(
                    entryId = "hist-1",
                    wordId = "w2",
                    result = "correct",
                    mode = "flashcard",
                    createdAt = "2026-04-21T10:00:00Z"
                )
            )
            assertEquals(1, roomDb.studyHistoryDao().getByWordId("w2").size)
        } finally {
            roomDb.close()
        }
    }

    @Test
    fun migrate4To5_preservesWordAndAddsNullableDemotionDate() = runTest {
        helper.createDatabase(TEST_DB, 4).apply {
            execSQL(
                """
                INSERT INTO User (user_id, email, display_name, is_active, create_at)
                VALUES ('u1', 'test@wordnest.app', 'Test', 1, '2026-04-20')
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO Deck (deck_id, user_id, name_deck, create_at, icon, color)
                VALUES ('d1', 'u1', 'Test', '2026-04-20', 'globe', 'yellow')
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO Word (word_id, deck_id, term, meaning, status, correct_streak,
                    wrong_count, interval_days, last_reviewed_at, create_at)
                VALUES ('w1', 'd1', 'bird', 'chim', 'bird', 0, 0, 0, '2026-04-20T08:00:00Z', '2026-04-20')
                """.trimIndent()
            )
            close()
        }

        helper.runMigrationsAndValidate(TEST_DB, 5, true, DbMigrations.MIGRATION_4_5).use { db ->
            db.query("SELECT term, last_reviewed_at, last_demoted_on FROM Word WHERE word_id = 'w1'").use {
                assertTrue(it.moveToFirst())
                assertEquals("bird", it.getString(0))
                assertEquals("2026-04-20T08:00:00Z", it.getString(1))
                assertTrue(it.isNull(2))
            }
        }
    }

    @Test
    fun migrate3To4_addsSettingUpdatedAtWithDefaultAndKeepsValues() = runTest {
        // 1. Tạo DB v3 với một người dùng và cài đặt sẵn có (chưa có cột updated_at)
        helper.createDatabase(TEST_DB, 3).apply {
            execSQL(
                """
                INSERT INTO `User` (`user_id`, `email`, `password_hash`, `display_name`, `is_active`, `create_at`, `last_login_at`)
                VALUES ('u1', 'khang@wordnest.app', 'hash', 'Khang', 1, '2026-04-20T08:00:00Z', '2026-04-20T08:00:00Z')
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO `setting` (`setting_id`, `user_id`, `reminder_enable`, `reminder_time`, `dark_mode`, `tts_enable`, `auto_suggest_enabled`)
                VALUES ('s1', 'u1', 1, '07:30', 1, 0, 0)
                """.trimIndent()
            )
            close()
        }

        // 2. Chạy MIGRATION_3_4 và xác thực schema v4 khớp 100% với app/schemas/.../4.json
        helper.runMigrationsAndValidate(
            TEST_DB,
            4,
            true,
            DbMigrations.MIGRATION_3_4
        ).close()

        // 3. Mở bằng phiên bản Room hiện tại và kiểm tra dữ liệu cài đặt còn nguyên
        val context = ApplicationProvider.getApplicationContext<Context>()
        val roomDb = Room.databaseBuilder(context, AppDatabase::class.java, TEST_DB)
            .addMigrations(*DbMigrations.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()

        try {
            val setting = roomDb.settingDao().getByUserId("u1")
            assertNotNull(setting)
            assertEquals("s1", setting!!.settingId)
            assertTrue(setting.reminderEnable)
            assertEquals("07:30", setting.reminderTime)
            assertTrue(setting.darkMode)
            assertFalse(setting.ttsEnable)
            assertFalse(setting.autoSuggestEnabled)
            // Cột mới nhận giá trị mặc định và parse được theo hợp đồng Firestore
            assertEquals(DbMigrations.DEFAULT_MIGRATED_UPDATED_AT, setting.updatedAt)
            Instant.parse(setting.updatedAt)

            // Ghi cài đặt sau migration cập nhật được updated_at
            roomDb.settingDao().setDarkMode("u1", false, "2026-05-01T00:00:00Z")
            val updated = roomDb.settingDao().getByUserId("u1")!!
            assertFalse(updated.darkMode)
            assertEquals("2026-05-01T00:00:00Z", updated.updatedAt)
        } finally {
            roomDb.close()
        }
    }

    @Test
    fun migrate5To6_addsEaseFactorDefault25_andPreservesDecksWordsHistoryAndDeleted() = runTest {
        helper.createDatabase(TEST_DB, 5).apply {
            execSQL(
                """
                INSERT INTO `User` (`user_id`, `email`, `password_hash`, `display_name`, `is_active`, `create_at`, `last_login_at`)
                VALUES ('u1', 'khang@wordnest.app', 'hash', 'Khang', 1, '2026-04-20T08:00:00Z', '2026-04-20T08:00:00Z')
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO `Deck` (`deck_id`, `user_id`, `name_deck`, `description`, `create_at`, `icon`, `color`, `updated_at`, `deleted`)
                VALUES
                    ('d1', 'u1', 'IELTS', 'Academic', '2026-04-20T08:00:00Z', 'globe', 'yellow', '2026-04-20T08:00:00Z', 0),
                    ('d-del', 'u1', 'Đã xóa', NULL, '2026-04-20T08:00:00Z', 'book', 'mint', '2026-04-21T08:00:00Z', 1)
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO `Word` (
                    `word_id`, `deck_id`, `term`, `meaning`, `phonetic`, `example`, `note`,
                    `status`, `correct_streak`, `wrong_count`, `interval_days`,
                    `next_review_at`, `last_reviewed_at`, `create_at`, `updated_at`, `deleted`
                ) VALUES
                    ('w1', 'd1', 'mitigate', 'giảm nhẹ', '/ˈmɪtɪɡeɪt/', 'Mitigate risk.', 'note-1', 'chick', 3, 1, 6, '2026-05-15', '2026-05-09T10:00:00Z', '2026-04-20T08:01:00Z', '2026-05-09T10:00:00Z', 0),
                    ('w2-del', 'd1', 'obsolete', 'lỗi thời', NULL, NULL, NULL, 'bird', 5, 0, 30, '2026-06-01', '2026-05-02T10:00:00Z', '2026-04-20T08:02:00Z', '2026-05-03T10:00:00Z', 1)
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO `study_history` (`entry_id`, `word_id`, `result`, `mode`, `created_at`)
                VALUES
                    ('h1', 'w1', 'correct', 'flashcard', '2026-05-09T10:00:00Z'),
                    ('h2', 'w2-del', 'wrong', 'quiz', '2026-05-02T10:00:00Z')
                """.trimIndent()
            )
            execSQL("UPDATE Word SET last_demoted_on = '2026-05-10' WHERE word_id = 'w1'")
            close()
        }

        val migratedSqlite = helper.runMigrationsAndValidate(
            TEST_DB,
            6,
            true,
            DbMigrations.MIGRATION_5_6,
        )
        migratedSqlite.query("PRAGMA foreign_key_check").use { cursor ->
            assertEquals("PRAGMA foreign_key_check must return 0 violations", 0, cursor.count)
        }
        migratedSqlite.close()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val roomDb = Room.databaseBuilder(context, AppDatabase::class.java, TEST_DB)
            .addMigrations(*DbMigrations.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()

        try {
            val w1 = roomDb.wordDao().getById("w1")
            assertNotNull(w1)
            assertEquals("mitigate", w1!!.term)
            assertEquals("giảm nhẹ", w1.meaning)
            assertEquals("note-1", w1.note)
            assertEquals("chick", w1.status)
            assertEquals(3, w1.correctStreak)
            assertEquals(1, w1.wrongCount)
            assertEquals(6, w1.intervalDays)
            assertEquals("2026-05-15", w1.nextReviewAt)
            assertEquals("2026-05-09T10:00:00Z", w1.lastReviewedAt)
            assertEquals(2.5, w1.easeFactor, 0.0001)
            assertEquals("2026-05-10", w1.lastDemotedOn)
            assertFalse(w1.deleted)

            val w2 = roomDb.wordDao().getByIdIncludingDeleted("w2-del")
            assertNotNull(w2)
            assertTrue(w2!!.deleted)
            assertEquals(2.5, w2.easeFactor, 0.0001)
            assertEquals("bird", w2.status)

            val deletedDeck = roomDb.deckDao().getByIdIncludingDeleted("d-del")
            assertNotNull(deletedDeck)
            assertTrue(deletedDeck!!.deleted)

            val history = roomDb.studyHistoryDao().getAllHistoryByUser("u1")
            assertEquals(2, history.size)
            assertEquals(setOf("h1", "h2"), history.map { it.entryId }.toSet())
        } finally {
            roomDb.close()
        }
    }

    @Test
    fun migrateSrsPreview5To6_addsDemotionColumnWithoutRecreatingEaseFactor() = runTest {
        helper.createDatabase(TEST_DB, 4).apply {
            execSQL("ALTER TABLE Word ADD COLUMN ease_factor REAL NOT NULL DEFAULT 2.5")
            version = 5
            close()
        }

        helper.runMigrationsAndValidate(TEST_DB, 6, true, DbMigrations.MIGRATION_5_6).close()
    }

    @Test
    fun migrate3To6_chainPreservesAllDataForeignKeysAndDefaultEaseFactor() = runTest {
        helper.createDatabase(TEST_DB, 3).apply {
            execSQL(
                """
                INSERT INTO `User` (`user_id`, `email`, `password_hash`, `display_name`, `is_active`, `create_at`, `last_login_at`)
                VALUES ('u1', 'khang@wordnest.app', 'hash', 'Khang', 1, '2026-04-20T08:00:00Z', '2026-04-20T08:00:00Z')
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO `setting` (`setting_id`, `user_id`, `reminder_enable`, `reminder_time`, `dark_mode`, `tts_enable`, `auto_suggest_enabled`)
                VALUES ('s1', 'u1', 1, '20:00', 0, 1, 1)
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO `Deck` (`deck_id`, `user_id`, `name_deck`, `description`, `create_at`, `icon`, `color`, `updated_at`, `deleted`)
                VALUES ('d1', 'u1', 'Cơ bản', NULL, '2026-04-20T08:00:00Z', 'book', 'mint', '2026-04-20T08:00:00Z', 0)
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO `Word` (
                    `word_id`, `deck_id`, `term`, `meaning`, `phonetic`, `example`, `note`,
                    `status`, `correct_streak`, `wrong_count`, `interval_days`,
                    `next_review_at`, `last_reviewed_at`, `create_at`, `updated_at`, `deleted`
                ) VALUES
                    ('w1', 'd1', 'nest', 'tổ chim', '/nest/', NULL, NULL, 'egg', 0, 0, 0, NULL, NULL, '2026-04-20T08:01:00Z', '2026-04-20T08:01:00Z', 0)
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO `study_history` (`entry_id`, `word_id`, `result`, `mode`, `created_at`)
                VALUES ('h1', 'w1', 'wrong', 'type_in', '2026-04-21T08:00:00Z')
                """.trimIndent()
            )
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            TEST_DB,
            6,
            true,
            DbMigrations.MIGRATION_3_4,
            DbMigrations.MIGRATION_4_5,
            DbMigrations.MIGRATION_5_6,
        )
        migrated.query("PRAGMA foreign_key_check").use { cursor ->
            assertEquals(0, cursor.count)
        }
        migrated.close()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val roomDb = Room.databaseBuilder(context, AppDatabase::class.java, TEST_DB)
            .addMigrations(*DbMigrations.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        try {
            val w1 = roomDb.wordDao().getById("w1")!!
            assertEquals(2.5, w1.easeFactor, 0.0001)
            assertEquals("egg", w1.status)
            assertNull(w1.lastReviewedAt)
            assertEquals(1, roomDb.studyHistoryDao().getAllHistoryByUser("u1").size)
            assertEquals(DbMigrations.DEFAULT_MIGRATED_UPDATED_AT, roomDb.settingDao().getByUserId("u1")?.updatedAt)
        } finally {
            roomDb.close()
        }
    }

    @Test
    fun migrate2To6_fullChainPreservesAllDataForeignKeysAndDefaultEaseFactor() = runTest {
        helper.createDatabase(TEST_DB, 2).apply {
            execSQL(
                """
                INSERT INTO `User` (`user_id`, `email`, `password_hash`, `display_name`, `is_active`, `create_at`, `last_login_at`)
                VALUES ('u1', 'khang@wordnest.app', 'hash', 'Khang', 1, '2026-04-20T08:00:00Z', '2026-04-20T08:00:00Z')
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO `Deck` (`deck_id`, `user_id`, `name_deck`, `description`, `create_at`, `icon`, `color`)
                VALUES ('d1', 'u1', 'Du lịch', 'Sân bay', '2026-04-20T08:00:00Z', 'plane', 'mint')
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO `Word` (
                    `word_id`, `deck_id`, `term`, `meaning`, `phonetic`, `example`, `note`,
                    `status`, `correct_streak`, `wrong_count`, `interval_days`,
                    `next_review_at`, `last_review_at`, `create_at`
                ) VALUES
                    ('w1', 'd1', 'airport', 'sân bay', '/ˈeəpɔːt/', 'At the airport.', 'note', 'BIRD', 5, 1, 21, '2026-05-11', '2026-04-20T09:00:00Z', '2026-04-20T08:01:00Z')
                """.trimIndent()
            )
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            TEST_DB,
            6,
            true,
            DbMigrations.MIGRATION_2_3,
            DbMigrations.MIGRATION_3_4,
            DbMigrations.MIGRATION_4_5,
            DbMigrations.MIGRATION_5_6,
        )
        migrated.query("PRAGMA foreign_key_check").use { cursor ->
            assertEquals(0, cursor.count)
        }
        migrated.close()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val roomDb = Room.databaseBuilder(context, AppDatabase::class.java, TEST_DB)
            .addMigrations(*DbMigrations.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        try {
            val w1 = roomDb.wordDao().getById("w1")!!
            assertEquals("bird", w1.status)
            assertEquals(5, w1.correctStreak)
            assertEquals(1, w1.wrongCount)
            assertEquals(21, w1.intervalDays)
            assertEquals("2026-05-11", w1.nextReviewAt)
            assertEquals("2026-04-20T09:00:00Z", w1.lastReviewedAt)
            assertEquals(2.5, w1.easeFactor, 0.0001)
            assertFalse(w1.deleted)
        } finally {
            roomDb.close()
        }
    }
}
