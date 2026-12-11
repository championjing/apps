package com.mixva.app.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mixva.app.data.db.entity.RecordEntity
import kotlinx.coroutines.test.runTest
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SchemaTest {
    private lateinit var db: MixVaDatabase
    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, MixVaDatabase::class.java)
            .addCallback(MixVaDatabase.CHECK_CALLBACK)
            .allowMainThreadQueries().build()
    }
    @After fun tearDown() = db.close()

    private fun rec(album: String? = null, saveState: String = "pending") = RecordEntity(
        fileName = "a.mp4", videoUri = "content://v", durationMs = 1000, offsetMs = 0,
        exportState = "exported", saveState = saveState, createdAt = 1, albumUri = album
    )

    @Test fun `duplicate album uri is rejected`() = runTest {
        val dao = db.recordDao()
        dao.insert(rec("content://album/1"))
        val rejected = try { dao.insert(rec("content://album/1")); false } catch (e: Exception) { true }
        Assert.assertTrue(rejected)
    }

    @Test fun `invalid save state is rejected by trigger`() = runTest {
        val rejected = try { db.recordDao().insert(rec(saveState = "bogus")); false } catch (e: Exception) { true }
        Assert.assertTrue(rejected)
    }

    @Test fun `invalid export state is rejected by trigger`() = runTest {
        val bad = rec().copy(exportState = "weird")
        val rejected = try { db.recordDao().insert(bad); false } catch (e: Exception) { true }
        Assert.assertTrue(rejected)
    }

    @Test fun `invalid state update is rejected by trigger`() = runTest {
        val dao = db.recordDao()
        val id = dao.insert(rec())
        val rejected = try { dao.setSaveState(id, "bogus"); false } catch (e: Exception) { true }
        Assert.assertTrue(rejected)
    }
}
