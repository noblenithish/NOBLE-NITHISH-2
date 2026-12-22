package com.example.core.database

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "memory_entries")
data class MemoryEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val label: String,
    val value: String,
    val category: String = "Preference",
    val source: String = "USER",
    val enabled: Boolean = true,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "execution_logs")
data class ExecutionLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val runId: String,
    val userRequest: String,
    val stepTitle: String,
    val actionId: String,
    val status: String,
    val detail: String,
    val requiresConfirmation: Boolean = false,
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(tableName = "captured_notifications")
data class CapturedNotificationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val snippet: String,
    val receivedAt: Long = System.currentTimeMillis()
)

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memory_entries ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<MemoryEntryEntity>>

    @Query("SELECT * FROM memory_entries WHERE enabled = 1 ORDER BY updatedAt DESC LIMIT 20")
    suspend fun getEnabledMemories(): List<MemoryEntryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: MemoryEntryEntity): Long

    @Query("UPDATE memory_entries SET enabled = :enabled, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean, updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM memory_entries WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM memory_entries")
    suspend fun clearAll()
}

@Dao
interface ExecutionLogDao {
    @Query("SELECT * FROM execution_logs ORDER BY timestamp DESC LIMIT 120")
    fun observeRecent(): Flow<List<ExecutionLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(log: ExecutionLogEntity): Long

    @Query("DELETE FROM execution_logs WHERE timestamp < :olderThanMillis")
    suspend fun pruneOlderThan(olderThanMillis: Long)

    @Query("DELETE FROM execution_logs")
    suspend fun clearAll()
}

@Dao
interface NotificationCaptureDao {
    @Query("SELECT * FROM captured_notifications ORDER BY receivedAt DESC LIMIT 40")
    fun observeRecent(): Flow<List<CapturedNotificationEntity>>

    @Query("SELECT * FROM captured_notifications ORDER BY receivedAt DESC LIMIT 10")
    suspend fun getLatestTen(): List<CapturedNotificationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: CapturedNotificationEntity): Long

    @Query("DELETE FROM captured_notifications WHERE id NOT IN (SELECT id FROM captured_notifications ORDER BY receivedAt DESC LIMIT 40)")
    suspend fun trimToLatestForty()

    @Query("DELETE FROM captured_notifications")
    suspend fun clearAll()
}

@Database(
    entities = [
        MemoryEntryEntity::class,
        ExecutionLogEntity::class,
        CapturedNotificationEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class JarvisDatabase : RoomDatabase() {
    abstract fun memoryDao(): MemoryDao
    abstract fun executionLogDao(): ExecutionLogDao
    abstract fun notificationCaptureDao(): NotificationCaptureDao

    companion object {
        @Volatile
        private var INSTANCE: JarvisDatabase? = null

        fun getInstance(context: Context): JarvisDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    JarvisDatabase::class.java,
                    "jarvis_local.db"
                ).fallbackToDestructiveMigration(true)
                    .build()
                    .also { INSTANCE = it }
            }
    }
}

class JarvisLocalRepository(private val db: JarvisDatabase) {
    val memories: Flow<List<MemoryEntryEntity>> = db.memoryDao().observeAll()
    val executionLogs: Flow<List<ExecutionLogEntity>> = db.executionLogDao().observeRecent()
    val capturedNotifications: Flow<List<CapturedNotificationEntity>> = db.notificationCaptureDao().observeRecent()

    suspend fun getEnabledMemories(): List<MemoryEntryEntity> = db.memoryDao().getEnabledMemories()

    suspend fun addOrUpdateMemory(label: String, value: String, category: String, source: String = "USER") {
        val cleanLabel = label.trim().take(60)
        val cleanValue = value.trim().take(240)
        if (cleanLabel.isBlank() || cleanValue.isBlank()) return
        db.memoryDao().upsert(
            MemoryEntryEntity(
                label = cleanLabel,
                value = cleanValue,
                category = category.trim().ifBlank { "Preference" }.take(32),
                source = source,
                enabled = true,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun setMemoryEnabled(id: Long, enabled: Boolean) = db.memoryDao().setEnabled(id, enabled)

    suspend fun deleteMemory(id: Long) = db.memoryDao().deleteById(id)

    suspend fun clearAllMemories() = db.memoryDao().clearAll()

    suspend fun logStep(
        runId: String,
        userRequest: String,
        stepTitle: String,
        actionId: String,
        status: String,
        detail: String,
        requiresConfirmation: Boolean = false
    ) {
        db.executionLogDao().insert(
            ExecutionLogEntity(
                runId = runId,
                userRequest = userRequest.take(240),
                stepTitle = stepTitle.take(120),
                actionId = actionId.take(64),
                status = status,
                detail = detail.take(400),
                requiresConfirmation = requiresConfirmation
            )
        )
    }

    suspend fun clearExecutionLogs() = db.executionLogDao().clearAll()

    suspend fun recordNotification(packageName: String, appLabel: String, title: String, snippet: String) {
        db.notificationCaptureDao().insert(
            CapturedNotificationEntity(
                packageName = packageName.take(120),
                appLabel = appLabel.take(60),
                title = title.take(120),
                snippet = snippet.take(300)
            )
        )
        db.notificationCaptureDao().trimToLatestForty()
    }

    suspend fun getLatestNotifications(): List<CapturedNotificationEntity> =
        db.notificationCaptureDao().getLatestTen()

    suspend fun clearCapturedNotifications() = db.notificationCaptureDao().clearAll()

    suspend fun wipeAllLocalData() {
        db.memoryDao().clearAll()
        db.executionLogDao().clearAll()
        db.notificationCaptureDao().clearAll()
    }
}
