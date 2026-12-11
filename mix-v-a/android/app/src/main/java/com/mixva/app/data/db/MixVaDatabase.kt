package com.mixva.app.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.mixva.app.data.db.entity.*

@Database(
    entities = [RecordEntity::class, TagEntity::class, RecordTagEntity::class,
        SaveOpEntity::class, CleanupRunEntity::class, PendingDeletionEntity::class],
    version = 1,
    exportSchema = true
)
abstract class MixVaDatabase : RoomDatabase() {
    abstract fun recordDao(): RecordDao
    abstract fun tagDao(): TagDao
    abstract fun saveOpDao(): SaveOpDao
    abstract fun pendingDeletionDao(): PendingDeletionDao
    abstract fun cleanupRunDao(): CleanupRunDao

    companion object {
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
