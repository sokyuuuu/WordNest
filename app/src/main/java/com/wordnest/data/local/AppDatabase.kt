package com.wordnest.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.wordnest.data.local.dao.AdminDao
import com.wordnest.data.local.dao.DeckDao
import com.wordnest.data.local.dao.QuizDao
import com.wordnest.data.local.dao.SettingDao
import com.wordnest.data.local.dao.StudyHistoryDao
import com.wordnest.data.local.dao.StudySessionDao
import com.wordnest.data.local.dao.UserDao
import com.wordnest.data.local.dao.WordDao
import com.wordnest.data.local.entity.Admin
import com.wordnest.data.local.entity.Deck
import com.wordnest.data.local.entity.Quiz
import com.wordnest.data.local.entity.QuizItem
import com.wordnest.data.local.entity.QuizOption
import com.wordnest.data.local.entity.Setting
import com.wordnest.data.local.entity.StudyHistory
import com.wordnest.data.local.entity.StudyItem
import com.wordnest.data.local.entity.Study_Session
import com.wordnest.data.local.entity.User
import com.wordnest.data.local.entity.Word
import com.wordnest.util.Constants
import com.wordnest.util.DateTimeUtil

@Database(
    entities = [
        Admin::class,
        User::class,
        Deck::class,
        Setting::class,
        Word::class,
        Study_Session::class,
        StudyItem::class,
        Quiz::class,
        QuizItem::class,
        QuizOption::class,
        StudyHistory::class
    ],
    version = 6,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun adminDao(): AdminDao
    abstract fun userDao(): UserDao
    abstract fun deckDao(): DeckDao
    abstract fun settingDao(): SettingDao
    abstract fun wordDao(): WordDao
    abstract fun studySessionDao(): StudySessionDao
    abstract fun quizDao(): QuizDao
    abstract fun studyHistoryDao(): StudyHistoryDao

    companion object {
        private const val DATABASE_NAME = "wordnest.db"

        @Volatile
        private var INSTANCE: AppDatabase? = null

        internal fun open(context: Context, name: String): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, name)
                .addMigrations(*DbMigrations.ALL_MIGRATIONS)
                .addCallback(object : Callback() {
                    override fun onOpen(db: SupportSQLiteDatabase) {
                        // Khởi tạo khóa ngoại cho dữ liệu khách, kể cả bản cài trước còn thiếu User.
                        db.execSQL(
                            """
                            INSERT OR IGNORE INTO `User` (user_id, email, display_name, is_active, create_at)
                            VALUES (?, ?, ?, 1, ?)
                            """.trimIndent(),
                            arrayOf(Constants.DEFAULT_USER_ID, "guest@wordnest.local", "Khách", DateTimeUtil.nowIso()),
                        )
                    }
                })
                .build()

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: open(context, DATABASE_NAME).also { INSTANCE = it }
            }
        }
    }
}
