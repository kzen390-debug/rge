package com.rge.aistudio.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        AiSessionEntity::class,
        AiMessageEntity::class,
        AiAuditEventEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class AiStudioDatabase : RoomDatabase() {
    abstract fun dao(): AiStudioDao

    companion object {
        @Volatile
        private var instance: AiStudioDatabase? = null

        fun getInstance(context: Context): AiStudioDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AiStudioDatabase::class.java,
                    "rge_ai_studio.db",
                ).build().also { instance = it }
            }
        }
    }
}
