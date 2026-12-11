package com.mixva.app.domain.usecase

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mixva.app.data.db.MixVaDatabase
import com.mixva.app.data.repo.FakeFileStore
import com.mixva.app.data.repo.RecordRepository
import kotlinx.coroutines.test.runTest
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RecoverStaleWorkUseCaseTest {
    private lateinit var db: MixVaDatabase
    private lateinit var repo: RecordRepository
    private lateinit var files: FakeFileStore
    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, MixVaDatabase::class.java).allowMainThreadQueries().build()
        repo = RecordRepository(db.recordDao(), db.saveOpDao(), db.pendingDeletionDao())
        files = FakeFileStore()
    }
    @After fun tearDown() = db.close()

    @Test fun `saving without active work becomes failed`() = runTest {
        val id = repo.createDraft("a.mp4", "u", 1, 0, 1)
        db.recordDao().setSaveState(id, "saving")
        RecoverStaleWorkUseCase(repo, files).recover(emptySet(), emptySet(), 2)
        Assert.assertEquals("failed", db.recordDao().byId(id)!!.saveState)
    }

    @Test fun `exporting with attempts under 3 is requeued`() = runTest {
        val id = repo.createDraft("a.mp4", "u", 1, 0, 1)
        db.recordDao().setExportState(id, "exporting")
        Assert.assertEquals(1, RecoverStaleWorkUseCase(repo, files).recover(emptySet(), emptySet(), 2))
        Assert.assertEquals("queued", db.recordDao().byId(id)!!.exportState)
    }

    @Test fun `saved with local copy is purged on recovery`() = runTest {
        val id = repo.createDraft("a.mp4", "u", 1, 0, 1)
        db.recordDao().update(db.recordDao().byId(id)!!.copy(saveState = "saved", localUri = "/tmp/a.mp4"))
        RecoverStaleWorkUseCase(repo, files).recover(emptySet(), emptySet(), 2)
        Assert.assertNull(db.recordDao().byId(id)!!.localUri)
        Assert.assertTrue(files.deleted.contains("/tmp/a.mp4"))
    }
}
