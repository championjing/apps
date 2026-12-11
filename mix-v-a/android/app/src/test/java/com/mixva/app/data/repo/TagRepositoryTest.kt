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
class TagRepositoryTest {
    private lateinit var db: MixVaDatabase
    private lateinit var repo: TagRepository
    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, MixVaDatabase::class.java).allowMainThreadQueries().build()
        repo = TagRepository(db.tagDao())
    }
    @After fun tearDown() = db.close()

    @Test fun `same tag name reused, linked tag survives orphan cleanup`() = runTest {
        val t1 = repo.getOrCreate("旅行", 1)
        val t2 = repo.getOrCreate("旅行", 2)
        Assert.assertEquals(t1, t2)
        repo.link(1L, t1)
        repo.deleteOrphans()
        Assert.assertNotNull(db.tagDao().byName("旅行"))
    }

    @Test fun `unlinked tag is removed by orphan cleanup`() = runTest {
        repo.getOrCreate("孤立", 1)
        repo.deleteOrphans()
        Assert.assertNull(db.tagDao().byName("孤立"))
    }
}
