package com.mixva.app.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.mixva.app.data.db.entity.*

@Database(
    entities = [RecordEntity::class, TagEntity::class, RecordTagEntity::class,
        SaveOpEntity::class, CleanupRunEntity::class, PendingDeletionEntity::class,
        GainRecordEntity::class],
    version = 2,
    exportSchema = true
)
abstract class MixVaDatabase : RoomDatabase() {
    abstract fun recordDao(): RecordDao
    abstract fun tagDao(): TagDao
    abstract fun saveOpDao(): SaveOpDao
    abstract fun pendingDeletionDao(): PendingDeletionDao
    abstract fun cleanupRunDao(): CleanupRunDao
    abstract fun gainRecordDao(): GainRecordDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS `gain_records` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `file_name` TEXT NOT NULL,
                    `album_uri` TEXT NOT NULL,
                    `source_name` TEXT NOT NULL,
                    `duration_ms` INTEGER NOT NULL,
                    `gain_db` REAL NOT NULL,
                    `preset` TEXT NOT NULL,
                    `lufs` REAL,
                    `true_peak` REAL,
                    `size_bytes` INTEGER NOT NULL,
                    `created_at` INTEGER NOT NULL)""")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_gain_records_created_at` ON `gain_records` (`created_at`)")
            }
        }

        val CHECK_CALLBACK = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TRIGGER trg_records_ins BEFORE INSERT ON records
                    WHEN NEW.save_state NOT IN ('pending','saving','saved','failed')
                      OR NEW.export_state NOT IN ('queued','exporting','exported','failed')
                    BEGIN SELECT RAISE(ABORT,'invalid record state'); END;""")
                db.execSQL("""CREATE TRIGGER trg_saveops_ins BEFORE INSERT ON save_ops
                    WHEN NEW.result NOT IN ('ok','duplicate','failed')
                    BEGIN SELECT RAISE(ABORT,'invalid save result'); END;""")
                db.execSQL("""CREATE TRIGGER trg_cleanuprun_ins BEFORE INSERT ON cleanup_runs
                    WHEN NEW.result NOT IN ('ok','partial','failed')
                    BEGIN SELECT RAISE(ABORT,'invalid cleanup result'); END;""")
                db.execSQL("""CREATE TRIGGER trg_pending_ins BEFORE INSERT ON pending_deletions
                    WHEN NEW.target NOT IN ('private','emitter')
                    BEGIN SELECT RAISE(ABORT,'invalid target'); END;""")
                db.execSQL("""CREATE TRIGGER trg_records_upd BEFORE UPDATE ON records
                    WHEN NEW.save_state NOT IN ('pending','saving','saved','failed')
                      OR NEW.export_state NOT IN ('queued','exporting','exported','failed')
                    BEGIN SELECT RAISE(ABORT,'invalid record state'); END;""")
                db.execSQL("""CREATE TRIGGER trg_saveops_upd BEFORE UPDATE ON save_ops
                    WHEN NEW.result NOT IN ('ok','duplicate','failed')
                    BEGIN SELECT RAISE(ABORT,'invalid save result'); END;""")
                db.execSQL("""CREATE TRIGGER trg_cleanuprun_upd BEFORE UPDATE ON cleanup_runs
                    WHEN NEW.result NOT IN ('ok','partial','failed')
                    BEGIN SELECT RAISE(ABORT,'invalid cleanup result'); END;""")
                db.execSQL("""CREATE TRIGGER trg_pending_upd BEFORE UPDATE ON pending_deletions
                    WHEN NEW.target NOT IN ('private','emitter')
                    BEGIN SELECT RAISE(ABORT,'invalid target'); END;""")
            }
        }
    }
}
