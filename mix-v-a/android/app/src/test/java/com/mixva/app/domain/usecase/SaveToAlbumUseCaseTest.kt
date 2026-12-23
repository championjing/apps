package com.mixva.app.domain.usecase

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mixva.app.data.db.MixVaDatabase
import com.mixva.app.data.repo.*
import kotlinx.coroutines.test.runTest
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SaveToAlbumUseCaseTest {
    private lateinit var db: MixVaDatabase
    private lateinit var repo: RecordRepository
    private lateinit var album: FakeAlbumRepository
    private lateinit var files: FakeFileStore
    private lateinit var useCase: SaveToAlbumUseCase
    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, MixVaDatabase::class.java)
            .addCallback(MixVaDatabase.CHECK_CALLBACK).allowMainThreadQueries().build()
        repo = RecordRepository(db.recordDao(), db.saveOpDao(), db.pendingDeletionDao())
        album = FakeAlbumRepository()
        files = FakeFileStore()
        useCase = SaveToAlbumUseCase(repo, album, files, "Movies/MixVA")
    }
    @After fun tearDown() = db.close()

    private suspend fun exportedWithLocal(name: String): Long {
        val id = repo.createDraft(name, "u", 1, 0, 1)
        db.recordDao().setExportState(id, "exported")
        db.recordDao().update(db.recordDao().byId(id)!!.copy(localUri = "/tmp/$name"))
        return id
    }

    @Test fun `save once then idempotent`() = runTest {
        val id = exportedWithLocal("v_mic_p0ms.mp4")
        Assert.assertEquals(SaveResult.Ok, useCase.save(id, "/tmp/v_mic_p0ms.mp4", 10))
        Assert.assertEquals(SaveResult.NotPending, useCase.save(id, "/tmp/v_mic_p0ms.mp4", 20))
        Assert.assertEquals(1, album.entries.size)
        Assert.assertEquals("saved", db.recordDao().byId(id)!!.saveState)
        Assert.assertNull(db.recordDao().byId(id)!!.localUri)
    }

    @Test fun `second record same file becomes duplicate`() = runTest {
        val a = exportedWithLocal("same.mp4")
        useCase.save(a, "/tmp/same.mp4", 10)
        val b = exportedWithLocal("same.mp4")
        Assert.assertEquals(SaveResult.Duplicate, useCase.save(b, "/tmp/same.mp4", 20))
        Assert.assertEquals(1, album.entries.size)
        Assert.assertEquals("saved", db.recordDao().byId(b)!!.saveState)
        Assert.assertNull(db.recordDao().byId(b)!!.albumUri)
    }

    @Test fun `album insert failure marks failed and logs op`() = runTest {
        val id = exportedWithLocal("fail.mp4")
        album.failNextInsert = true
        Assert.assertTrue(useCase.save(id, "/tmp/fail.mp4", 10) is SaveResult.Failed)
        Assert.assertEquals("failed", db.recordDao().byId(id)!!.saveState)
        Assert.assertEquals(2, repo.nextSaveAttempt(id))
    }

    @Test fun `album display name uses exported local file name`() = runTest {
        val id = repo.createDraft("VID_1.mp4", "u", 1, 0, 1)
        db.recordDao().update(db.recordDao().byId(id)!!.copy(localUri = "/tmp/MixVA_VID_1.mp4"))
        db.recordDao().setExportState(id, "exported")
        Assert.assertEquals(SaveResult.Ok, useCase.save(id, "/tmp/MixVA_VID_1.mp4", 10))
        Assert.assertEquals("MixVA_VID_1.mp4", album.entries.values.first().displayName)
    }

    @Test fun `delete failure enqueues pending deletion`() = runTest {
        val id = exportedWithLocal("keep.mp4")
        files.failDelete = true
        useCase.save(id, "/tmp/keep.mp4", 10)
        Assert.assertEquals("saved", db.recordDao().byId(id)!!.saveState)
        Assert.assertEquals(1, repo.pendingPrivate().size)
    }
}
