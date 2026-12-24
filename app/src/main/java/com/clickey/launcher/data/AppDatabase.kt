package com.clickey.launcher.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "notes")
data class NoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val content: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "todos")
data class TodoEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    val done: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "extensions")
data class ExtensionEntity(
    @PrimaryKey val alias: String,
    val type: String,
    val target: String,
    val aiExposed: Boolean = false,
    val allowAiWrite: Boolean = false,
    val networkMode: String = "loopback",
    val natExternalPort: Int = 0,
    val backgroundAllowed: Boolean = false,
    val servicePort: Int = 0
)

@Entity(tableName = "skills")
data class SkillEntity(
    @PrimaryKey val name: String,
    val description: String,
    val enabled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "oc_sessions")
data class OcSessionEntity(
    @PrimaryKey val key: String,
    val label: String,
    val totalTokens: Long = 0,
    val contextTokens: Long = 0,
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val estimatedCostUsd: Double = 0.0,
    val model: String? = null,
    val agentId: String? = null,
    val permissionMode: String? = null,
    val updatedAt: Long = 0
)

@Entity(tableName = "oc_messages", primaryKeys = ["sessionKey", "localId"])
data class OcMessageEntity(
    val sessionKey: String,
    val localId: String,
    val remoteId: String? = null,
    val role: String,
    val text: String,
    val timestamp: Long,
    val pending: Boolean = false,
    val failed: Boolean = false
)

@Entity(tableName = "oc_outbox")
data class OcOutboxEntity(
    @PrimaryKey val idempotencyKey: String,
    val sessionKey: String,
    val message: String,
    val attachmentsJson: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val attempts: Int = 0
)

@Dao
interface NoteDao {
    @Query("SELECT * FROM notes ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes ORDER BY updatedAt DESC LIMIT :limit")
    suspend fun recent(limit: Int = 10): List<NoteEntity>

    @Insert
    suspend fun insert(note: NoteEntity): Long

    @Delete
    suspend fun delete(note: NoteEntity)

    @Query("DELETE FROM notes WHERE id = :id")
    suspend fun deleteById(id: Long): Int
}

@Dao
interface TodoDao {
    @Query("SELECT * FROM todos ORDER BY done ASC, createdAt DESC")
    fun observeAll(): Flow<List<TodoEntity>>

    @Query("SELECT * FROM todos WHERE done = 0 ORDER BY createdAt DESC LIMIT :limit")
    suspend fun pending(limit: Int = 10): List<TodoEntity>

    @Insert
    suspend fun insert(todo: TodoEntity): Long

    @Query("UPDATE todos SET done = 1 WHERE id = :id")
    suspend fun markDone(id: Long): Int

    @Query("UPDATE todos SET done = 0 WHERE id = :id")
    suspend fun reopen(id: Long): Int

    @Query("DELETE FROM todos WHERE id = :id")
    suspend fun deleteById(id: Long): Int
}

@Dao
interface ExtensionDao {
    @Query("SELECT * FROM extensions ORDER BY alias ASC")
    fun observeAll(): Flow<List<ExtensionEntity>>

    @Query("SELECT * FROM extensions WHERE alias = :alias LIMIT 1")
    suspend fun get(alias: String): ExtensionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(ext: ExtensionEntity)

    @Query("DELETE FROM extensions WHERE alias = :alias")
    suspend fun delete(alias: String): Int
}

@Dao
interface SkillDao {
    @Query("SELECT * FROM skills ORDER BY name ASC")
    fun observeAll(): Flow<List<SkillEntity>>

    @Query("SELECT * FROM skills WHERE name = :name LIMIT 1")
    suspend fun get(name: String): SkillEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(skill: SkillEntity)

    @Query("DELETE FROM skills WHERE name = :name")
    suspend fun delete(name: String): Int
}

@Dao
interface OcCacheDao {
    @Query("SELECT * FROM oc_sessions ORDER BY updatedAt DESC")
    fun observeSessions(): Flow<List<OcSessionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSessions(sessions: List<OcSessionEntity>)

    @Query("DELETE FROM oc_sessions WHERE `key` = :key")
    suspend fun deleteSession(key: String)

    @Query("SELECT * FROM oc_messages WHERE sessionKey = :sessionKey ORDER BY timestamp ASC, localId ASC")
    fun observeMessages(sessionKey: String): Flow<List<OcMessageEntity>>

    @Query("SELECT * FROM oc_messages WHERE sessionKey = :sessionKey ORDER BY timestamp DESC LIMIT :limit")
    suspend fun recentMessages(sessionKey: String, limit: Int): List<OcMessageEntity>

    @Query("SELECT * FROM oc_messages WHERE sessionKey = :sessionKey AND TRIM(text) != '' ORDER BY timestamp DESC, localId DESC LIMIT 1")
    fun observeLatestMessage(sessionKey: String): Flow<OcMessageEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessages(messages: List<OcMessageEntity>)

    @Query("DELETE FROM oc_messages WHERE sessionKey = :sessionKey")
    suspend fun clearMessages(sessionKey: String)

    /** 只清掉已同步过的消息，还在发（pending）或需要重发（failed）的保留 */
    @Query("DELETE FROM oc_messages WHERE sessionKey = :sessionKey AND pending = 0 AND failed = 0")
    suspend fun clearSyncedMessages(sessionKey: String)

    @Query("UPDATE oc_messages SET pending = 0, failed = :failed WHERE sessionKey = :sessionKey AND localId = :localId")
    suspend fun markMessageState(sessionKey: String, localId: String, failed: Boolean)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun enqueueOutbox(item: OcOutboxEntity)

    @Query("SELECT * FROM oc_outbox ORDER BY createdAt ASC")
    suspend fun pendingOutbox(): List<OcOutboxEntity>

    @Query("DELETE FROM oc_outbox WHERE idempotencyKey = :idempotencyKey")
    suspend fun removeOutbox(idempotencyKey: String)

    @Query("UPDATE oc_outbox SET attempts = attempts + 1 WHERE idempotencyKey = :idempotencyKey")
    suspend fun bumpOutboxAttempt(idempotencyKey: String)
}

@Database(
    entities = [
        NoteEntity::class, TodoEntity::class, ExtensionEntity::class, SkillEntity::class,
        OcSessionEntity::class, OcMessageEntity::class, OcOutboxEntity::class
    ],
    version = 5,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun noteDao(): NoteDao
    abstract fun todoDao(): TodoDao
    abstract fun extensionDao(): ExtensionDao
    abstract fun skillDao(): SkillDao
    abstract fun ocCacheDao(): OcCacheDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE extensions ADD COLUMN aiExposed INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE extensions ADD COLUMN allowAiWrite INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `skills` (" +
                        "`name` TEXT NOT NULL, " +
                        "`description` TEXT NOT NULL, " +
                        "`enabled` INTEGER NOT NULL DEFAULT 1, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`name`))"
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE extensions ADD COLUMN networkExposed INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE extensions ADD COLUMN backgroundAllowed INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE extensions ADD COLUMN servicePort INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `extensions_new` (" +
                        "`alias` TEXT NOT NULL, " +
                        "`type` TEXT NOT NULL, " +
                        "`target` TEXT NOT NULL, " +
                        "`aiExposed` INTEGER NOT NULL DEFAULT 0, " +
                        "`allowAiWrite` INTEGER NOT NULL DEFAULT 0, " +
                        "`networkMode` TEXT NOT NULL DEFAULT 'loopback', " +
                        "`natExternalPort` INTEGER NOT NULL DEFAULT 0, " +
                        "`backgroundAllowed` INTEGER NOT NULL DEFAULT 0, " +
                        "`servicePort` INTEGER NOT NULL DEFAULT 0, " +
                        "PRIMARY KEY(`alias`))"
                )
                db.execSQL(
                    "INSERT INTO `extensions_new` (`alias`, `type`, `target`, `aiExposed`, `allowAiWrite`, `networkMode`, `natExternalPort`, `backgroundAllowed`, `servicePort`) " +
                        "SELECT `alias`, `type`, `target`, `aiExposed`, `allowAiWrite`, " +
                        "CASE WHEN `networkExposed` THEN 'passthrough' ELSE 'loopback' END, 0, `backgroundAllowed`, `servicePort` FROM `extensions`"
                )
                db.execSQL("DROP TABLE `extensions`")
                db.execSQL("ALTER TABLE `extensions_new` RENAME TO `extensions`")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `oc_sessions` (" +
                        "`key` TEXT NOT NULL, `label` TEXT NOT NULL, `totalTokens` INTEGER NOT NULL DEFAULT 0, " +
                        "`contextTokens` INTEGER NOT NULL DEFAULT 0, `inputTokens` INTEGER NOT NULL DEFAULT 0, " +
                        "`outputTokens` INTEGER NOT NULL DEFAULT 0, `estimatedCostUsd` REAL NOT NULL DEFAULT 0, " +
                        "`model` TEXT, `agentId` TEXT, `permissionMode` TEXT, `updatedAt` INTEGER NOT NULL DEFAULT 0, " +
                        "PRIMARY KEY(`key`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `oc_messages` (" +
                        "`sessionKey` TEXT NOT NULL, `localId` TEXT NOT NULL, `remoteId` TEXT, " +
                        "`role` TEXT NOT NULL, `text` TEXT NOT NULL, `timestamp` INTEGER NOT NULL, " +
                        "`pending` INTEGER NOT NULL DEFAULT 0, `failed` INTEGER NOT NULL DEFAULT 0, " +
                        "PRIMARY KEY(`sessionKey`, `localId`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `oc_outbox` (" +
                        "`idempotencyKey` TEXT NOT NULL, `sessionKey` TEXT NOT NULL, `message` TEXT NOT NULL, " +
                        "`attachmentsJson` TEXT, `createdAt` INTEGER NOT NULL, `attempts` INTEGER NOT NULL DEFAULT 0, " +
                        "PRIMARY KEY(`idempotencyKey`))"
                )
            }
        }
    }
}
