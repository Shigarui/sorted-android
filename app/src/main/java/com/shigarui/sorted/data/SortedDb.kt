package com.shigarui.sorted.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface SortRuleDao {
    @Query("SELECT * FROM sort_rules ORDER BY priority ASC, createdAt ASC")
    fun observeAll(): Flow<List<SortRuleEntity>>

    @Query("SELECT * FROM sort_rules ORDER BY priority ASC, createdAt ASC")
    suspend fun getAll(): List<SortRuleEntity>

    @Query("SELECT * FROM sort_rules WHERE id = :id")
    suspend fun getById(id: String): SortRuleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rule: SortRuleEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rules: List<SortRuleEntity>)

    @Delete
    suspend fun delete(rule: SortRuleEntity)

    @Query("DELETE FROM sort_rules WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("UPDATE sort_rules SET totalMoved = totalMoved + :delta, lastRunAt = :at WHERE id = :id")
    suspend fun recordRun(id: String, delta: Int, at: Long)
}

@Dao
interface FolderSortConfigDao {
    @Query("SELECT * FROM folder_sort_configs ORDER BY folderLabel ASC")
    fun observeAll(): Flow<List<FolderSortConfigEntity>>

    @Query("SELECT * FROM folder_sort_configs")
    suspend fun getAll(): List<FolderSortConfigEntity>

    @Query("SELECT * FROM folder_sort_configs WHERE folderKey = :key")
    suspend fun get(key: String): FolderSortConfigEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(config: FolderSortConfigEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(configs: List<FolderSortConfigEntity>)

    @Query("DELETE FROM folder_sort_configs WHERE folderKey = :key")
    suspend fun delete(key: String)
}

@Dao
interface AuditLogDao {
    @Query("SELECT * FROM audit_logs ORDER BY timestamp DESC LIMIT 500")
    fun observeRecent(): Flow<List<AuditLogEntity>>

    @Query("SELECT * FROM audit_logs ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecent(limit: Int = 500): List<AuditLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: AuditLogEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBatch(entries: List<AuditLogEntity>)

    @Query("SELECT * FROM copy_receipts WHERE ruleId = :rule AND path = :path")
    suspend fun receipt(rule: String, path: String): CopyReceipt?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun recordCopy(entry: CopyReceipt)

    @Query("DELETE FROM copy_receipts WHERE ruleId = :id")
    suspend fun clearReceipts(id: String)

    @Query("UPDATE audit_logs SET status = :status, detail = :detail WHERE id = :id")
    suspend fun updateStatus(id: String, status: String, detail: String)

    @Query("DELETE FROM audit_logs WHERE timestamp < :cutoffMs")
    suspend fun pruneOlderThan(cutoffMs: Long): Int

    @Query("DELETE FROM audit_logs")
    suspend fun clearAll()
}

@Dao
interface FailedTransferDao {
    @Query("SELECT * FROM failed_transfers WHERE status != 'RESOLVED' ORDER BY createdAt DESC")
    fun observePending(): Flow<List<FailedTransferEntity>>

    @Query("SELECT * FROM failed_transfers WHERE status != 'RESOLVED' ORDER BY createdAt ASC")
    suspend fun getPending(): List<FailedTransferEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: FailedTransferEntity)

    @Query("DELETE FROM failed_transfers WHERE ruleId = :id")
    suspend fun clearRule(id: String)

    @Query("DELETE FROM failed_transfers WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM failed_transfers WHERE status = 'RESOLVED'")
    suspend fun purgeResolved()
}

@Dao
interface BookmarkDao {
    @Query("SELECT * FROM bookmarks ORDER BY orderIndex ASC, label ASC")
    fun observeAll(): Flow<List<BookmarkEntity>>

    @Query("SELECT * FROM bookmarks ORDER BY orderIndex ASC, label ASC")
    suspend fun getAll(): List<BookmarkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(bookmark: BookmarkEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(bookmarks: List<BookmarkEntity>)

    @Query("DELETE FROM bookmarks WHERE id = :id")
    suspend fun deleteById(id: String)
}

@androidx.room.Entity(tableName = "copy_receipts", primaryKeys = ["ruleId", "path"])
data class CopyReceipt(val ruleId: String, val path: String, val fingerprint: String, val destination: String)

@Database(
    entities = [
        SortRuleEntity::class,
        FolderSortConfigEntity::class,
        AuditLogEntity::class,
        FailedTransferEntity::class,
        BookmarkEntity::class,
        CopyReceipt::class,
    ],
    version = 4,
    exportSchema = false,
)
abstract class SortedDb : RoomDatabase() {
    abstract fun rules(): SortRuleDao
    abstract fun folderConfigs(): FolderSortConfigDao
    abstract fun auditLogs(): AuditLogDao
    abstract fun failedTransfers(): FailedTransferDao
    abstract fun bookmarks(): BookmarkDao

    companion object {
        /** 0.3.9: delete + auto-extract rules. Keeps existing rules instead of wiping the DB. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sort_rules ADD COLUMN olderThanHours INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE sort_rules ADD COLUMN deleteAfterExtract INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS copy_receipts (ruleId TEXT NOT NULL, path TEXT NOT NULL, fingerprint TEXT NOT NULL, destination TEXT NOT NULL, PRIMARY KEY(ruleId,path))")
            }
        }

        /** 1.0.61: a schedule per rule and per folder. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sort_rules ADD COLUMN schedule TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE folder_sort_configs ADD COLUMN schedule TEXT NOT NULL DEFAULT ''")
            }
        }
        fun build(ctx: Context): SortedDb =
            Room.databaseBuilder(ctx.applicationContext, SortedDb::class.java, "sorted.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .build()
    }
}
