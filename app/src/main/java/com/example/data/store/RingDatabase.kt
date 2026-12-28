package com.example.data.store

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
import com.example.data.model.MacroEntity
import com.example.data.model.ShellHistoryEntity
import com.example.data.model.TransferTaskEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface MacroDao {
    @Query("SELECT * FROM macros ORDER BY isPreset DESC, category ASC, id ASC")
    fun observeAll(): Flow<List<MacroEntity>>

    @Query("SELECT COUNT(*) FROM macros")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(macro: MacroEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(macros: List<MacroEntity>)

    @Delete
    suspend fun delete(macro: MacroEntity)

    @Query("DELETE FROM macros WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface ShellHistoryDao {
    @Query("SELECT * FROM shell_history ORDER BY timestampMs DESC LIMIT 100")
    fun observeRecent(): Flow<List<ShellHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: ShellHistoryEntity)

    @Query("DELETE FROM shell_history")
    suspend fun clearAll()
}

@Dao
interface TransferTaskDao {
    @Query("SELECT * FROM transfer_tasks ORDER BY startedAtMs DESC")
    fun observeAll(): Flow<List<TransferTaskEntity>>

    @Query("SELECT * FROM transfer_tasks ORDER BY startedAtMs DESC")
    suspend fun getAllSnapshot(): List<TransferTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(task: TransferTaskEntity)

    @Query("DELETE FROM transfer_tasks WHERE status != 'RUNNING'")
    suspend fun deleteFinished()

    @Query("UPDATE transfer_tasks SET status = 'FAILED', message = :reason WHERE status = 'RUNNING'")
    suspend fun markInterruptedRunningAsFailed(reason: String = "Interrupted by app restart — tap Retry")
}

@Database(
    entities = [MacroEntity::class, ShellHistoryEntity::class, TransferTaskEntity::class],
    version = 2,
    exportSchema = false
)
abstract class RingDatabase : RoomDatabase() {
    abstract fun macroDao(): MacroDao
    abstract fun shellHistoryDao(): ShellHistoryDao
    abstract fun transferTaskDao(): TransferTaskDao

    companion object {
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `transfer_tasks` (
                        `id` TEXT NOT NULL,
                        `fileName` TEXT NOT NULL,
                        `sourceNode` TEXT NOT NULL,
                        `sourcePath` TEXT NOT NULL,
                        `targetNode` TEXT NOT NULL,
                        `targetPath` TEXT NOT NULL,
                        `targetDir` TEXT NOT NULL,
                        `totalBytes` INTEGER NOT NULL,
                        `transferredBytes` INTEGER NOT NULL,
                        `speedMBps` REAL NOT NULL,
                        `routeUsed` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `message` TEXT NOT NULL,
                        `startedAtMs` INTEGER NOT NULL,
                        `isSaf` INTEGER NOT NULL,
                        `safUriString` TEXT,
                        `isUriUpload` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        @Volatile
        private var INSTANCE: RingDatabase? = null

        fun getInstance(context: Context): RingDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    RingDatabase::class.java,
                    "ringhub.db"
                ).addMigrations(MIGRATION_1_2).build().also { INSTANCE = it }
            }
    }
}

class MacroRepository(
    private val macroDao: MacroDao,
    private val historyDao: ShellHistoryDao
) {
    val allMacros: Flow<List<MacroEntity>> = macroDao.observeAll()
    val shellHistory: Flow<List<ShellHistoryEntity>> = historyDao.observeRecent()

    suspend fun ensureDefaultPresets() {
        if (macroDao.count() == 0) {
            macroDao.insertAll(defaultPresets())
        }
    }

    suspend fun saveMacro(macro: MacroEntity) = macroDao.insert(macro)
    suspend fun deleteMacro(macro: MacroEntity) = macroDao.delete(macro)
    suspend fun addHistory(entry: ShellHistoryEntity) = historyDao.insert(entry)
    suspend fun clearHistory() = historyDao.clearAll()

    companion object {
        fun defaultPresets(): List<MacroEntity> = listOf(
            // PC Presets
            MacroEntity(
                title = "System Status",
                target = "PC",
                command = "",
                category = "PC",
                accentHex = "#10B981",
                isPreset = true,
                specialAction = "PC_SYSTEM_STATUS"
            ),
            MacroEntity(
                title = "PC Screenshot",
                target = "PC",
                command = "",
                category = "PC",
                accentHex = "#22D3EE",
                isPreset = true,
                specialAction = "PC_SCREENSHOT"
            ),
            MacroEntity(
                title = "Clipboard Sync",
                target = "PC",
                command = "",
                category = "PC",
                accentHex = "#A78BFA",
                isPreset = true,
                specialAction = "PC_CLIPBOARD_READ"
            ),
            MacroEntity(
                title = "Send PC Toast",
                target = "PC",
                command = "RingHub S23 Ultra online",
                category = "PC",
                accentHex = "#22D3EE",
                isPreset = true,
                specialAction = "PC_NOTIFY"
            ),
            MacroEntity(
                title = "Restart Web PTY",
                target = "PC",
                command = "web-pty-terminal",
                category = "PC",
                accentHex = "#F59E0B",
                isPreset = true,
                specialAction = "PC_RESTART_WEB_PTY"
            ),
            MacroEntity(
                title = "Restart Ngrok",
                target = "PC",
                command = "",
                category = "PC",
                accentHex = "#F59E0B",
                isPreset = true,
                specialAction = "PC_RESTART_NGROK"
            ),
            MacroEntity(
                title = "ADB Connect S23",
                target = "PC",
                command = "",
                category = "PC",
                accentHex = "#10B981",
                isPreset = true,
                specialAction = "PC_ADB_CONNECT_S23"
            ),
            MacroEntity(
                title = "Restart Tunnel-Hub",
                target = "PC",
                command = "tunnel-hub",
                category = "PC",
                accentHex = "#F59E0B",
                isPreset = true,
                specialAction = "PC_RESTART_TUNNEL_HUB"
            ),
            // A8 Presets
            MacroEntity(
                title = "a8-ring status",
                target = "A8",
                command = "cat /run/a8-ring.json 2>/dev/null || a8-ring status 2>/dev/null || ls -la /etc/a8-ring",
                category = "A8",
                accentHex = "#10B981",
                isPreset = true
            ),
            MacroEntity(
                title = "a8-ring reconcile",
                target = "A8",
                command = "",
                category = "A8",
                accentHex = "#22D3EE",
                isPreset = true,
                specialAction = "A8_RECONCILE"
            ),
            MacroEntity(
                title = "a8-tailscale status",
                target = "A8",
                command = "a8-tailscale status 2>&1 || tailscale --socket=/run/tailscale/tailscaled.sock status 2>&1",
                category = "A8",
                accentHex = "#10B981",
                isPreset = true
            ),
            MacroEntity(
                title = "A8 Ngrok URL",
                target = "A8",
                command = "wget -qO- http://127.0.0.1:4040/api/tunnels 2>/dev/null || curl -s http://127.0.0.1:4040/api/tunnels",
                category = "A8",
                accentHex = "#A78BFA",
                isPreset = true
            ),
            MacroEntity(
                title = "A8 ADB → S23",
                target = "A8",
                command = "adb connect 100.75.185.36:5555 && adb devices -l",
                category = "A8",
                accentHex = "#22D3EE",
                isPreset = true
            ),
            MacroEntity(
                title = "Check /a8-ring Vault",
                target = "A8",
                command = "ls -lah /a8-ring /etc/a8-ring /run/a8-ring* 2>&1",
                category = "A8",
                accentHex = "#94A3B8",
                isPreset = true
            ),
            MacroEntity(
                title = "Restart a8-tunnel",
                target = "A8",
                command = "kill \$(cat /run/a8-tunnel.pid 2>/dev/null) 2>/dev/null || true; sleep 1; ps | grep -E 'a8-mcp|a8-tunnel|a8-tailscale|a8-ring' | grep -v grep",
                category = "A8",
                accentHex = "#F59E0B",
                isPreset = true
            ),
            MacroEntity(
                title = "Reboot A8",
                target = "A8",
                command = "reboot",
                category = "A8",
                accentHex = "#EF4444",
                isPreset = true,
                confirmBeforeRun = true
            ),
            // Sync / Triangle
            MacroEntity(
                title = "Verify 3-Node Triangle",
                target = "TRIANGLE",
                command = "",
                category = "SYNC",
                accentHex = "#10B981",
                isPreset = true,
                specialAction = "TRIANGLE"
            )
        )
    }
}
