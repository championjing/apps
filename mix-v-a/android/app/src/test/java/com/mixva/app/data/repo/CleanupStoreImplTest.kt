package com.mixva.app.data.repo

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mixva.app.data.db.MixVaDatabase
import com.mixva.app.data.db.entity.CleanupRunEntity
import com.mixva.app.data.db.entity.RecordEntity
import com.mixva.app.domain.cleanup.PendingInsert
import kotlinx.coroutines.test.runTest
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CleanupStoreImplTest {
    private lateinit var db: MixVaDatabase
    private lateinit var store: CleanupStoreImpl

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, MixVaDatabase::class.java)
            .addCallback(MixVaDatabase.CHECK_CALLBACK).allowMainThreadQueries().build()
        store = CleanupStoreImpl(db)
    }

    @After fun tearDown() = db.close()

    private fun rec(id: Long, createdAt: Long = 1) = RecordEntity(
        id = id, fileName = "f$id.mp4", videoUri = "v$id", durationMs = 1000,
        offsetMs = 0, exportState = "exported", saveState = "pending",
        localUri = "/p/$id.mp4", createdAt = createdAt
    )

    @Test fun `applyDeletions deletes purges and dedups pending`() = runTest {
        db.recordDao().insert(rec(1)); db.recordDao().insert(rec(2))
        val ins = listOf(PendingInsert(null, "private", "/p/a"))
        store.applyDeletions(setOf(1L), setOf(2L), ins, 100)
        Assert.assertNull(db.recordDao().byId(1))
        val r2 = db.recordDao().byId(2)!!
        Assert.assertNull(r2.localUri)
        Assert.assertEquals("failed", r2.exportState)
        Assert.assertEquals("pending", r2.saveState)
        Assert.assertEquals(100L, r2.localUriPurgedAt)
        store.applyDeletions(emptySet(), emptySet(), ins, 200)
        Assert.assertEquals(1, db.pendingDeletionDao().byTarget("private").size)
    }

    @Test fun `trim keeps newest`() = runTest {
        repeat(3) { db.cleanupRunDao().insert(CleanupRunEntity(cutoffDays = 10, result = "ok", startedAt = it.toLong())) }
        db.cleanupRunDao().trim(2)
        Assert.assertEquals(2, db.cleanupRunDao().count())
    }
}
