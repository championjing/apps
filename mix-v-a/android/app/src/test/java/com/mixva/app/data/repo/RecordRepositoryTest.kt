package com.mixva.app.data.repo

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mixva.app.data.db.MixVaDatabase
import kotlinx.coroutines.test.runTest
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RecordRepositoryTest {
    private lateinit var db: MixVaDatabase
    private lateinit var repo: RecordRepository
    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, MixVaDatabase::class.java)
            .addCallback(MixVaDatabase.CHECK_CALLBACK).allowMainThreadQueries().build()
        repo = RecordRepository(db.recordDao(), db.saveOpDao(), db.pendingDeletionDao())
    }
    @After fun tearDown() = db.close()

    @Test fun `claim succeeds once then returns zero`() = runTest {
        val id = repo.createDraft("a.mp4", "u", 1, 0, 1)
        Assert.assertEquals(1, repo.claimSave(id))
        Assert.assertEquals(0, repo.claimSave(id))
    }

    @Test fun `rejects unknown save state`() = runTest {
        Assert.assertThrows(IllegalArgumentException::class.java) { runTest { repo.setSaveStateForTest(1, "bogus") } }
    }
}
