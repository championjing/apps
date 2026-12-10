# mix-v-a 内录音轨合成 App · 实施计划

> **For agentic workers:** REQUIRED: Use superpowers:subagent-driven-development (if subagents available) or superpowers:executing-plans to implement this plan. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 把 `designs/mic-sync-mobile` 原型落成可运行的小米 15 Android App：时间戳匹配 WAV、波形对齐、换轨导出、SQLite 记录/标签、幂等保存相册、5/10 天清理与发射器管理、三档试听。

**Architecture:** 单 module `app`，包内分层 `ui/domain/data/media/storage`；长任务用 WorkManager，Room 状态机为唯一真相；对齐算法纯 Kotlin 可单测，FFmpegKit 通过 `MediaPort` 接口隔离。

**Tech Stack:** Kotlin 2.0、Jetpack Compose、Room 2.6、WorkManager 2.10、Media3、FFmpegKit full 6.0-2、Robolectric + JUnit4 + kotlinx-coroutines-test。

**Spec:** `docs/superpowers/specs/2026-12-10-mixva-tech-design.md`（权威）

## 全局约定

- 工程根目录：`android/`。
- 测试命令统一：`cd android && ./gradlew :app:testDebugUnitTest --tests "<FQCN>"`。
- 每个 Task 结束提交一次；提交信息用 `feat(m1): ...` / `test(m1): ...`。
- 里程碑：Chunk 1 = M1 数据层/状态机/幂等；Chunk 2 = M2a/M2b 流水线+对齐+试听；Chunk 3 = M3 清理+发射器；Chunk 4 = M4 UI 打磨。
- Chunk 1 只依赖 Robolectric + 内存 Room + Fake，不依赖真机与 FFmpeg。

---

## Chunk 1a: M1 数据层 + 状态机 + 保存幂等（Task 1–6）

**产出：** 可独立测试的 Room 数据库（含触发器级 CHECK）、导出/保存状态机、保存相册幂等编排（Fake 相册）、冷启动恢复。

### Task 1: 初始化 Android 工程与测试依赖

**Files:**
- Create: `android/settings.gradle.kts`
- Create: `android/build.gradle.kts`
- Create: `android/gradle.properties`
- Create: `android/app/build.gradle.kts`
- Create: `android/app/src/main/AndroidManifest.xml`
- Create: `android/app/src/main/java/com/mixva/app/MixVaApp.kt`

- [ ] **Step 1: 写 Gradle 设置**

`android/settings.gradle.kts`：

```kotlin
pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositories { google(); mavenCentral() } }
rootProject.name = "mixva"
include(":app")
```

`android/gradle.properties`：

```properties
org.gradle.jvmargs=-Xmx2048m
android.useAndroidX=true
kotlin.code.style=official
```

- [ ] **Step 2: 写根构建与 app 构建**

`android/build.gradle.kts`：

```kotlin
plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("com.google.devtools.ksp") version "2.0.21-1.0.28" apply false
}
```

`android/app/build.gradle.kts`：

```kotlin
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
}
android {
    namespace = "com.mixva.app"
    compileSdk = 35
    defaultConfig { applicationId = "com.mixva.app"; minSdk = 29; targetSdk = 35 }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isIncludeAndroidResources = true }
}
ksp { arg("room.schemaLocation", "$projectDir/schemas") }
dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.13")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.room:room-testing:2.6.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
```

> 环境提示：本机若 Robolectric 4.13 不接受 `targetSdk 35`，在各测试类加 `@Config(sdk = [34])`；若 Room 2.6.1 + KSP2 编译异常，`gradle.properties` 加 `ksp.useKSP2=false`。先跑通再继续。

- [ ] **Step 3: 写 manifest 与 Application**

`android/app/src/main/AndroidManifest.xml`：

```xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application android:name=".MixVaApp" android:label="MixVA" android:theme="@android:style/Theme.Material.Light.NoActionBar" />
</manifest>
```

`android/app/src/main/java/com/mixva/app/MixVaApp.kt`：

```kotlin
package com.mixva.app
import android.app.Application
class MixVaApp : Application()
```

- [ ] **Step 4: 生成 wrapper 并验证构建**

Run: `cd android && gradle wrapper --gradle-version 8.11.1 && ./gradlew :app:assembleDebug`
Expected: `BUILD SUCCESSFUL`（无系统 gradle 时用 Android Studio 生成 wrapper 后重跑）。

- [ ] **Step 5: Commit**

```bash
git add android
git commit -m "feat(m1): scaffold android project with room and workmanager"
```

### Task 2: Room 实体、DAO、数据库与触发器级 CHECK

**Files:**
- Create: `android/app/src/main/java/com/mixva/app/data/db/entity/RecordEntity.kt`
- Create: `.../data/db/entity/TagEntity.kt`
- Create: `.../data/db/entity/RecordTagEntity.kt`
- Create: `.../data/db/entity/SaveOpEntity.kt`
- Create: `.../data/db/entity/CleanupRunEntity.kt`（仅建表，DAO 留待 M3）
- Create: `.../data/db/entity/PendingDeletionEntity.kt`
- Create: `.../data/db/RecordDao.kt`
- Create: `.../data/db/TagDao.kt`
- Create: `.../data/db/SaveOpDao.kt`
- Create: `.../data/db/PendingDeletionDao.kt`
- Create: `.../data/db/MixVaDatabase.kt`
- Test: `android/app/src/test/java/com/mixva/app/data/db/SchemaTest.kt`

- [ ] **Step 1: 写失败测试（唯一索引 + 触发器 CHECK）**

`SchemaTest.kt`：

```kotlin
package com.mixva.app.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mixva.app.data.db.entity.RecordEntity
import kotlinx.coroutines.test.runTest
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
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
```

- [ ] **Step 2: 运行确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.data.db.SchemaTest"`
Expected: FAIL（类未定义）。

- [ ] **Step 3: 写实体**

`RecordEntity.kt`：

```kotlin
package com.mixva.app.data.db.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

// 唯一索引对 NULL 视为互异，等价于 spec 的部分唯一索引
@Entity(tableName = "records", indices = [
    Index(value = ["album_uri"], unique = true),
    Index(value = ["created_at"]),
    Index(value = ["save_state"])
])
data class RecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val fileName: String,
    val videoUri: String,
    val durationMs: Long,
    val offsetMs: Long,
    val sourceWav: String? = null,
    val sourceUri: String? = null,
    val videoStamp: String? = null,
    val localUri: String? = null,
    val localUriPurgedAt: Long? = null,
    val albumUri: String? = null,
    val exportState: String = "queued",
    val exportProgress: Int = 0,
    val exportAttempts: Int = 0,
    val saveState: String = "pending",
    val emitterDeletedAt: Long? = null,
    val createdAt: Long
)
```

`TagEntity.kt`：

```kotlin
package com.mixva.app.data.db.entity
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
@Entity(tableName = "tags", indices = [Index(value = ["name"], unique = true)])
data class TagEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String, val createdAt: Long)
```

`RecordTagEntity.kt`：

```kotlin
package com.mixva.app.data.db.entity
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
@Entity(
    tableName = "record_tags", primaryKeys = ["record_id", "tag_id"],
    foreignKeys = [
        ForeignKey(entity = RecordEntity::class, parentColumns = ["id"], childColumns = ["record_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = TagEntity::class, parentColumns = ["id"], childColumns = ["tag_id"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index("record_id"), Index("tag_id")]
)
data class RecordTagEntity(val record_id: Long, val tag_id: Long)
```

`SaveOpEntity.kt`：

```kotlin
package com.mixva.app.data.db.entity
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
@Entity(
    tableName = "save_ops",
    foreignKeys = [ForeignKey(entity = RecordEntity::class, parentColumns = ["id"], childColumns = ["record_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("record_id"), Index(value = ["record_id", "attempt"], unique = true)]
)
data class SaveOpEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val record_id: Long, val attempt: Int, val result: String,
    val started_at: Long, val finished_at: Long? = null
)
```

`CleanupRunEntity.kt`：

```kotlin
package com.mixva.app.data.db.entity
import androidx.room.Entity
import androidx.room.PrimaryKey
@Entity(tableName = "cleanup_runs")
data class CleanupRunEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val cutoffDays: Int, val deletedRecords: Int = 0, val freedBytes: Long = 0,
    val emitterDeletedCount: Int = 0, val result: String,
    val startedAt: Long, val finishedAt: Long? = null
)
```

`PendingDeletionEntity.kt`：

```kotlin
package com.mixva.app.data.db.entity
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
@Entity(
    tableName = "pending_deletions",
    foreignKeys = [ForeignKey(entity = RecordEntity::class, parentColumns = ["id"], childColumns = ["record_id"], onDelete = ForeignKey.SET_NULL)],
    indices = [Index("record_id")]
)
data class PendingDeletionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val recordId: Long? = null, val target: String, val uri: String,
    val attempts: Int = 0, val lastError: String? = null, val createdAt: Long
)
```

> Room 声明外键后自动开启 `PRAGMA foreign_keys=ON`；生产库 Builder 需 `.setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)`。

- [ ] **Step 4: 写 DAO**

`RecordDao.kt`：

```kotlin
package com.mixva.app.data.db

import androidx.room.*
import com.mixva.app.data.db.entity.RecordEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface RecordDao {
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insert(r: RecordEntity): Long
    @Update suspend fun update(r: RecordEntity)
    @Query("SELECT * FROM records WHERE id=:id") suspend fun byId(id: Long): RecordEntity?
    @Query("SELECT * FROM records ORDER BY created_at DESC") fun observeAll(): Flow<List<RecordEntity>>
    @Query("UPDATE records SET save_state='saving' WHERE id=:id AND save_state='pending'") suspend fun claimSave(id: Long): Int
    @Query("UPDATE records SET save_state=:state WHERE id=:id") suspend fun setSaveState(id: Long, state: String)
    @Query("UPDATE records SET export_state=:state WHERE id=:id") suspend fun setExportState(id: Long, state: String)
    @Query("UPDATE records SET local_uri=NULL, local_uri_purged_at=:ts WHERE id=:id") suspend fun purgeLocal(id: Long, ts: Long)
    @Query("SELECT * FROM records WHERE save_state='saving'") suspend fun savingRows(): List<RecordEntity>
    @Query("SELECT * FROM records WHERE export_state IN ('queued','exporting')") suspend fun inFlightExportRows(): List<RecordEntity>
    @Query("SELECT * FROM records WHERE save_state='saved' AND local_uri IS NOT NULL") suspend fun savedWithLocal(): List<RecordEntity>
    @Query("DELETE FROM records WHERE id=:id") suspend fun deleteById(id: Long)
}
```

`TagDao.kt`：

```kotlin
package com.mixva.app.data.db

import androidx.room.*
import com.mixva.app.data.db.entity.RecordTagEntity
import com.mixva.app.data.db.entity.TagEntity

@Dao
interface TagDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertTag(t: TagEntity): Long
    @Query("SELECT * FROM tags WHERE name=:name") suspend fun byName(name: String): TagEntity?
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun link(rt: RecordTagEntity)
    @Query("DELETE FROM record_tags WHERE record_id=:recordId AND tag_id=:tagId") suspend fun unlink(recordId: Long, tagId: Long)
    @Query("DELETE FROM tags WHERE id NOT IN (SELECT tag_id FROM record_tags)") suspend fun deleteOrphans()
}
```

`SaveOpDao.kt`：

```kotlin
package com.mixva.app.data.db

import androidx.room.*
import com.mixva.app.data.db.entity.SaveOpEntity

@Dao
interface SaveOpDao {
    @Query("SELECT COALESCE(MAX(attempt),0)+1 FROM save_ops WHERE record_id=:recordId") suspend fun nextAttempt(recordId: Long): Int
    @Insert suspend fun insert(op: SaveOpEntity): Long
    @Query("DELETE FROM save_ops WHERE record_id=:recordId") suspend fun deleteFor(recordId: Long)
}
```

`PendingDeletionDao.kt`：

```kotlin
package com.mixva.app.data.db

import androidx.room.*
import com.mixva.app.data.db.entity.PendingDeletionEntity

@Dao
interface PendingDeletionDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(p: PendingDeletionEntity): Long
    @Query("SELECT * FROM pending_deletions WHERE target=:target") suspend fun byTarget(target: String): List<PendingDeletionEntity>
    @Query("DELETE FROM pending_deletions WHERE id=:id") suspend fun delete(id: Long)
    @Query("UPDATE pending_deletions SET attempts=attempts+1, last_error=:err WHERE id=:id") suspend fun bump(id: Long, err: String?)
}
```

- [ ] **Step 5: 写数据库与 CHECK 触发器**

`MixVaDatabase.kt`：

```kotlin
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
```

> 内存测试库已在 Task 2 Step 1 挂 `CHECK_CALLBACK`，触发器生效。

- [ ] **Step 6: 运行测试通过**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.data.db.SchemaTest"`
Expected: PASS（3 个用例，非法状态被触发器拒绝）。

Run: `test -f android/app/schemas/com.mixva.app.data.db.MixVaDatabase/1.json && echo schema-ok`
Expected: `schema-ok`（验证 G：exportSchema 产物已生成）。

- [ ] **Step 7: Commit**

```bash
git add android
git commit -m "feat(m1): add room entities, daos, trigger checks and schema"
```

### Task 3: 导出/保存状态机

**Files:**
- Create: `.../domain/state/ExportState.kt`
- Create: `.../domain/state/SaveState.kt`
- Test: `android/app/src/test/java/com/mixva/app/domain/state/StateMachineTest.kt`

- [ ] **Step 1: 写失败测试**

```kotlin
package com.mixva.app.domain.state
import org.junit.Assert.*
import org.junit.Test
class StateMachineTest {
    @Test fun `export transitions`() {
        assertEquals(ExportState.EXPORTING, ExportState.QUEUED.next())
        assertEquals(ExportState.EXPORTED, ExportState.EXPORTING.next())
        assertEquals(ExportState.FAILED, ExportState.EXPORTING.fail())
        assertEquals(ExportState.QUEUED, ExportState.FAILED.retry())
        assertNull(ExportState.EXPORTED.next())
    }
    @Test fun `save transitions`() {
        assertEquals(SaveState.SAVING, SaveState.PENDING.next())
        assertEquals(SaveState.SAVED, SaveState.SAVING.next())
        assertEquals(SaveState.FAILED, SaveState.SAVING.fail())
        assertEquals(SaveState.PENDING, SaveState.FAILED.retry())
        assertNull(SaveState.SAVED.next())
    }
}
```

- [ ] **Step 2: 运行确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.state.StateMachineTest"`
Expected: FAIL。

- [ ] **Step 3: 实现**

`ExportState.kt`：

```kotlin
package com.mixva.app.domain.state
enum class ExportState(val db: String) {
    QUEUED("queued"), EXPORTING("exporting"), EXPORTED("exported"), FAILED("failed");
    fun next(): ExportState? = when (this) { QUEUED -> EXPORTING; EXPORTING -> EXPORTED; FAILED -> QUEUED; EXPORTED -> null }
    fun fail(): ExportState { require(this == EXPORTING); return FAILED }
    fun retry(): ExportState { require(this == FAILED); return QUEUED }
    companion object { fun from(db: String) = entries.first { it.db == db } }
}
```

`SaveState.kt`：

```kotlin
package com.mixva.app.domain.state
enum class SaveState(val db: String) {
    PENDING("pending"), SAVING("saving"), SAVED("saved"), FAILED("failed");
    fun next(): SaveState? = when (this) { PENDING -> SAVING; SAVING -> SAVED; FAILED -> PENDING; SAVED -> null }
    fun fail(): SaveState { require(this == SAVING); return FAILED }
    fun retry(): SaveState { require(this == FAILED); return PENDING }
    companion object { fun from(db: String) = entries.first { it.db == db } }
}
```

- [ ] **Step 4: 运行测试通过**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.state.StateMachineTest"`
Expected: PASS。

- [ ] **Step 5: Commit**

```bash
git add android
git commit -m "feat(m1): add export and save state machines"
```

### Task 4: RecordRepository（占坑与状态流转）

**Files:**
- Create: `.../data/repo/RecordRepository.kt`
- Test: `android/app/src/test/java/com/mixva/app/data/repo/RecordRepositoryTest.kt`

- [ ] **Step 1: 写失败测试**

```kotlin
package com.mixva.app.data.repo

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mixva.app.data.db.MixVaDatabase
import kotlinx.coroutines.test.runTest
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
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
        Assert.assertThrows(IllegalArgumentException::class.java) { repo.setSaveStateForTest(1, "bogus") }
    }
}
```

- [ ] **Step 2: 运行确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.data.repo.RecordRepositoryTest"`
Expected: FAIL。

- [ ] **Step 3: 实现**

```kotlin
package com.mixva.app.data.repo

import com.mixva.app.data.db.*
import com.mixva.app.data.db.entity.*
import com.mixva.app.domain.state.SaveState

class RecordRepository(
    private val records: RecordDao,
    private val saveOps: SaveOpDao,
    private val deletions: PendingDeletionDao
) {
    suspend fun createDraft(fileName: String, videoUri: String, durationMs: Long, offsetMs: Long, createdAt: Long): Long =
        records.insert(RecordEntity(fileName = fileName, videoUri = videoUri, durationMs = durationMs,
            offsetMs = offsetMs, createdAt = createdAt, exportState = "queued", saveState = "pending"))

    suspend fun claimSave(id: Long): Int = records.claimSave(id)

    suspend fun setSaveStateForTest(id: Long, state: String) {
        val parsed = SaveState.entries.firstOrNull { it.db == state } ?: throw IllegalArgumentException("unknown save state $state")
        records.setSaveState(id, parsed.db)
    }

    suspend fun recordById(id: Long) = records.byId(id)
    suspend fun nextSaveAttempt(id: Long) = saveOps.nextAttempt(id)
    suspend fun logSave(id: Long, attempt: Int, result: String, now: Long) =
        saveOps.insert(SaveOpEntity(record_id = id, attempt = attempt, result = result, started_at = now, finished_at = now))
    suspend fun markSaved(id: Long, uri: String?, now: Long) = records.update(records.byId(id)!!.copy(saveState = "saved", albumUri = uri))
    suspend fun markSaveFailed(id: Long, now: Long) = records.setSaveState(id, "failed")
    suspend fun consumeLocal(id: Long, now: Long) = records.purgeLocal(id, now)
    suspend fun setExportState(id: Long, state: String) = records.setExportState(id, state)
    suspend fun savingRows() = records.savingRows()
    suspend fun inFlightExportRows() = records.inFlightExportRows()
    suspend fun savedWithLocal() = records.savedWithLocal()
    suspend fun incrementExportAttempts(id: Long) { val r = records.byId(id)!!; records.update(r.copy(exportAttempts = r.exportAttempts + 1)) }
    suspend fun pendingPrivate(): List<PendingDeletionEntity> = deletions.byTarget("private")
    suspend fun enqueueDeletion(recordId: Long?, target: String, uri: String, now: Long) =
        deletions.insert(PendingDeletionEntity(recordId = recordId, target = target, uri = uri, createdAt = now))
    suspend fun clearDeletion(id: Long) = deletions.delete(id)
}
```

- [ ] **Step 4: 运行测试通过**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.data.repo.RecordRepositoryTest"`
Expected: PASS。

- [ ] **Step 5: Commit**

```bash
git add android
git commit -m "feat(m1): add record repository with save claim"
```

### Task 5: AlbumRepository 接口与 Fake

**Files:**
- Create: `.../data/repo/AlbumRepository.kt`
- Create: `android/app/src/test/java/com/mixva/app/data/repo/FakeAlbumRepository.kt`

- [ ] **Step 1: 定义接口**

```kotlin
package com.mixva.app.data.repo
data class AlbumEntry(val uri: String, val displayName: String)
interface AlbumRepository {
    suspend fun findCompleted(displayName: String, relativePath: String): AlbumEntry?
    suspend fun purgeStalePending(displayName: String, relativePath: String, now: Long)
    suspend fun insert(displayName: String, relativePath: String, localPath: String): AlbumEntry
    suspend fun delete(uri: String)
}
```

- [ ] **Step 2: 写 Fake**

```kotlin
package com.mixva.app.data.repo
class FakeAlbumRepository : AlbumRepository {
    val entries = mutableMapOf<String, AlbumEntry>()
    var failNextInsert = false
    override suspend fun findCompleted(displayName: String, relativePath: String) = entries[displayName]
    override suspend fun purgeStalePending(displayName: String, relativePath: String, now: Long) {}
    override suspend fun insert(displayName: String, relativePath: String, localPath: String): AlbumEntry {
        if (failNextInsert) { failNextInsert = false; throw java.io.IOException("disk full") }
        return AlbumEntry("content://album/$displayName", displayName).also { entries[displayName] = it }
    }
    override suspend fun delete(uri: String) { entries.remove(uri.substringAfterLast('/')) }
}
```

- [ ] **Step 3: 编译并提交**

Run: `cd android && ./gradlew :app:compileDebugUnitTestKotlin`
Expected: `BUILD SUCCESSFUL`。

```bash
git add android
git commit -m "feat(m1): add album repository port and fake"
```

### Task 6: SaveToAlbumUseCase（幂等编排）

**Files:**
- Create: `.../domain/usecase/SaveToAlbumUseCase.kt`
- Create: `.../data/repo/FileStore.kt`
- Test: `android/app/src/test/java/com/mixva/app/data/repo/FakeFileStore.kt`
- Test: `android/app/src/test/java/com/mixva/app/domain/usecase/SaveToAlbumUseCaseTest.kt`

- [ ] **Step 1: 写失败测试**

```kotlin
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

@RunWith(RobolectricTestRunner::class)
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

    @Test fun `delete failure enqueues pending deletion`() = runTest {
        val id = exportedWithLocal("keep.mp4")
        files.failDelete = true
        useCase.save(id, "/tmp/keep.mp4", 10)
        Assert.assertEquals("saved", db.recordDao().byId(id)!!.saveState)
        Assert.assertEquals(1,repo.pendingPrivate().size)
    }
}
```

- [ ] **Step 2: 运行确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.usecase.SaveToAlbumUseCaseTest"`
Expected: FAIL。

- [ ] **Step 3: 实现**

`.../data/repo/FileStore.kt`：

```kotlin
package com.mixva.app.data.repo
interface FileStore { fun delete(path: String): Boolean }
```

`.../domain/usecase/SaveToAlbumUseCase.kt`：

```kotlin
package com.mixva.app.domain.usecase

import android.database.sqlite.SQLiteConstraintException
import com.mixva.app.data.repo.AlbumRepository
import com.mixva.app.data.repo.FileStore
import com.mixva.app.data.repo.RecordRepository

sealed interface SaveResult {
    data object Ok : SaveResult
    data object Duplicate : SaveResult
    data object NotPending : SaveResult
    data class Failed(val message: String) : SaveResult
}

class SaveToAlbumUseCase(
    private val repo: RecordRepository,
    private val album: AlbumRepository,
    private val fileStore: FileStore,
    private val relativePath: String
) {
    suspend fun save(recordId: Long, localPath: String, now: Long): SaveResult {
        if (repo.claimSave(recordId) != 1) return SaveResult.NotPending
        val record = repo.recordById(recordId) ?: return SaveResult.NotPending
        val name = record.fileName
        return try {
            album.purgeStalePending(name, relativePath, now)
            val existing = album.findCompleted(name, relativePath)
            val entry = existing ?: album.insert(name, relativePath, localPath)
            val duplicate = existing != null
            try {
                repo.markSaved(recordId, entry.uri, now)
                repo.logSave(recordId, repo.nextSaveAttempt(recordId), if (duplicate) "duplicate" else "ok", now)
                finalizeLocal(recordId, localPath, now)
                if (duplicate) SaveResult.Duplicate else SaveResult.Ok
            } catch (e: SQLiteConstraintException) {
                repo.markSaved(recordId, null, now)
                repo.logSave(recordId, repo.nextSaveAttempt(recordId), "duplicate", now)
                finalizeLocal(recordId, localPath, now)
                SaveResult.Duplicate
            }
        } catch (e: Exception) {
            repo.markSaveFailed(recordId, now)
            repo.logSave(recordId, repo.nextSaveAttempt(recordId), "failed", now)
            SaveResult.Failed(e.message ?: "save failed")
        }
    }

    private suspend fun finalizeLocal(recordId: Long, localPath: String, now: Long) {
        val deleted = fileStore.delete(localPath)
        repo.consumeLocal(recordId, now)
        if (!deleted) repo.enqueueDeletion(recordId, "private", localPath, now)
    }
}
```

`android/app/src/test/java/com/mixva/app/data/repo/FakeFileStore.kt`：

```kotlin
package com.mixva.app.data.repo
class FakeFileStore : FileStore {
    var failDelete = false
    val deleted = mutableListOf<String>()
    override fun delete(path: String): Boolean {
        if (failDelete) return false
        deleted += path
        return true
    }
}
```

- [ ] **Step 4: 运行测试通过**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.usecase.SaveToAlbumUseCaseTest"`
Expected: PASS（3 个用例）。

- [ ] **Step 5: Commit**

```bash
git add android
git commit -m "feat(m1): implement idempotent save-to-album use case"
```

## Chunk 1b: M1 冷启动恢复 + 标签关联（Task 7–8）

### Task 7: 冷启动恢复

**Files:**
- Create: `.../domain/usecase/RecoverStaleWorkUseCase.kt`
- Test: `android/app/src/test/java/com/mixva/app/domain/usecase/RecoverStaleWorkUseCaseTest.kt`

- [ ] **Step 1: 写失败测试**

```kotlin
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

@RunWith(RobolectricTestRunner::class)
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
```

- [ ] **Step 2: 运行确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.usecase.RecoverStaleWorkUseCaseTest"`
Expected: FAIL。

- [ ] **Step 3: 实现**

```kotlin
package com.mixva.app.domain.usecase

import com.mixva.app.data.repo.FileStore
import com.mixva.app.data.repo.RecordRepository

class RecoverStaleWorkUseCase(
    private val repo: RecordRepository,
    private val fileStore: FileStore
) {
    suspend fun recover(activeSaveNames: Set<String>, activeExportIds: Set<Long>, now: Long): Int {
        repo.savingRows().filter { it.fileName !in activeSaveNames }.forEach { repo.markSaveFailed(it.id, now) }
        repo.savedWithLocal().forEach { row ->
            val path = row.localUri ?: return@forEach
            val deleted = fileStore.delete(path)
            repo.consumeLocal(row.id, now)
            if (!deleted) repo.enqueueDeletion(row.id, "private", path, now)
        }
        var requeued = 0
        repo.inFlightExportRows().filter { it.id !in activeExportIds }.forEach { row ->
            if (row.exportAttempts < 3) { repo.setExportState(row.id, "queued"); requeued++ }
            else repo.setExportState(row.id, "failed")
        }
        return requeued
    }
}
```

> 需在 `RecordRepository` 补 `suspend fun savedWithLocal() = records.savedWithLocal()`。

- [ ] **Step 4: 运行测试通过**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.usecase.RecoverStaleWorkUseCaseTest"`
Expected: PASS。

- [ ] **Step 5: Commit**

```bash
git add android
git commit -m "feat(m1): add cold-start recovery for stale work"
```

### Task 8: 标签关联

**Files:**
- Create: `.../data/repo/TagRepository.kt`
- Test: `android/app/src/test/java/com/mixva/app/data/repo/TagRepositoryTest.kt`

- [ ] **Step 1: 写失败测试**

```kotlin
package com.mixva.app.data.repo

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mixva.app.data.db.MixVaDatabase
import kotlinx.coroutines.test.runTest
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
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
```

- [ ] **Step 2: 运行确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.data.repo.TagRepositoryTest"`
Expected: FAIL。

- [ ] **Step 3: 实现**

```kotlin
package com.mixva.app.data.repo

import com.mixva.app.data.db.TagDao
import com.mixva.app.data.db.entity.RecordTagEntity
import com.mixva.app.data.db.entity.TagEntity

class TagRepository(private val tags: TagDao) {
    suspend fun getOrCreate(name: String, now: Long): Long {
        tags.byName(name)?.let { return it.id }
        tags.insertTag(TagEntity(name = name, createdAt = now))
        return tags.byName(name)!!.id
    }
    suspend fun link(recordId: Long, tagId: Long) = tags.link(RecordTagEntity(recordId, tagId))
    suspend fun unlink(recordId: Long, tagId: Long) = tags.unlink(recordId, tagId)
    suspend fun deleteOrphans() = tags.deleteOrphans()
}
```

- [ ] **Step 4: 全量回归**

Run: `cd android && ./gradlew :app:testDebugUnitTest`
Expected: PASS（Chunk 1 全部用例）。

- [ ] **Step 5: Commit**

```bash
git add android
git commit -m "feat(m1): add tag repository and finish m1 data layer"
```

---

## Chunk 2a: M2 时间戳匹配 + 波形对齐算法（纯 Kotlin，验证 H）

**产出：** 时间戳解析与候选排序（验证 M2 正则锁定入口）、1kHz 粗定位 + 16kHz 细化的归一化互相关对齐、置信度分级（≥0.80 / 0.55–0.80 / <0.55）。全部纯 Kotlin，可脱离 Android 单测，不依赖 FFmpegKit。

### Task 9: 时间戳解析与候选匹配

**Files:**
- Create: `.../domain/model/WavCandidate.kt`
- Create: `.../domain/match/TimestampParser.kt`
- Create: `.../domain/match/MatchUseCase.kt`
- Test: `android/app/src/test/java/com/mixva/app/domain/match/TimestampParserTest.kt`
- Test: `android/app/src/test/java/com/mixva/app/domain/match/MatchUseCaseTest.kt`

- [ ] **Step 1: 写失败测试（解析）**

`TimestampParserTest.kt`：

```kotlin
package com.mixva.app.domain.match

import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class TimestampParserTest {
    private val p = TimestampParser()

    @Test fun `parses VID underscore with seconds`() {
        assertEquals(epoch(2026, 12, 10, 9, 30, 45), p.parse("VID_20261210_093045.mp4"))
    }

    @Test fun `parses without VID and without seconds`() {
        assertEquals(epoch(2026, 12, 10, 9, 30, 0), p.parse("20261210-0930.wav"))
    }

    @Test fun `parses compact with underscore`() {
        assertEquals(epoch(2026, 1, 2, 3, 4, 5), p.parse("20260102_030405.WAV"))
    }

    @Test fun `returns null for non timestamp name`() {
        assertNull(p.parse("recording.wav"))
    }

    @Test fun `returns null for impossible date`() {
        assertNull(p.parse("20261399_999999.wav"))
    }

    private fun epoch(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int): Long =
        ZonedDateTime.of(y, mo, d, h, mi, s, 0, ZoneId.systemDefault()).toInstant().toEpochMilli()
}
```

- [ ] **Step 2: 运行确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.match.TimestampParserTest"`
Expected: FAIL（类未定义）。

- [ ] **Step 3: 实现**

`.../domain/match/TimestampParser.kt`：

```kotlin
package com.mixva.app.domain.match

import java.time.LocalDateTime
import java.time.ZoneId

class TimestampParser {
    private val re = Regex(
        """^(?:VID[_-]?)?(\d{4})(\d{2})(\d{2})[_-]?(\d{2})(\d{2})(\d{2})?(?:[_-].*)?$"""
    )

    fun parse(fileName: String): Long? {
        val base = fileName.substringBeforeLast('.', fileName)
        val m = re.matchEntire(base) ?: return null
        val g = m.groupValues
        val second = g[6].ifBlank { "0" }.toInt()
        return try {
            LocalDateTime.of(g[1].toInt(), g[2].toInt(), g[3].toInt(), g[4].toInt(), g[5].toInt(), second)
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli()
        } catch (e: Exception) {
            null
        }
    }
}
```

- [ ] **Step 4: 运行确认通过**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.match.TimestampParserTest"`
Expected: PASS（5 个用例）。

> 联调期用真实样本锁定正则：把样本文件名补进 `TimestampParserTest`，断言解析出预期时间；若格式不符再调整 `re` 并更新本测试。

- [ ] **Step 5: 写失败测试（候选排序）**

`WavCandidate.kt`：

```kotlin
package com.mixva.app.domain.model

data class WavCandidate(val fileName: String, val uri: String, val timestampMs: Long?)
```

`MatchUseCaseTest.kt`：

```kotlin
package com.mixva.app.domain.match

import com.mixva.app.domain.model.WavCandidate
import org.junit.Assert.*
import org.junit.Test

class MatchUseCaseTest {
    private val use = MatchUseCase()

    @Test fun `ranks by absolute time difference`() {
        val video = 1_000_000L
        val c = listOf(
            WavCandidate("a.wav", "u-a", video + 5000),
            WavCandidate("b.wav", "u-b", video - 1000),
            WavCandidate("c.wav", "u-c", null)
        )
        assertEquals(listOf("b.wav", "a.wav"), use.rank(video, c).map { it.fileName })
    }

    @Test fun `drops candidates without timestamp`() {
        val video = 1L
        val c = listOf(WavCandidate("x.wav", "u", null))
        assertTrue(use.rank(video, c).isEmpty())
    }

    @Test fun `limits to five`() {
        val video = 0L
        val c = (1..8).map { WavCandidate("c$it.wav", "u$it", it * 1000L) }
        assertEquals(5, use.rank(video, c).size)
    }

    @Test fun `empty input yields empty`() {
        assertTrue(use.rank(0L, emptyList()).isEmpty())
    }
}
```

- [ ] **Step 6: 运行确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.match.MatchUseCaseTest"`
Expected: FAIL（类未定义）。

- [ ] **Step 7: 实现**

`.../domain/match/MatchUseCase.kt`：

```kotlin
package com.mixva.app.domain.match

import com.mixva.app.domain.model.WavCandidate
import kotlin.math.abs

class MatchUseCase(private val limit: Int = 5) {
    fun rank(videoTimestampMs: Long, candidates: List<WavCandidate>): List<WavCandidate> =
        candidates
            .filter { it.timestampMs != null }
            .sortedBy { abs(it.timestampMs!! - videoTimestampMs) }
            .take(limit)
}
```

- [ ] **Step 8: 运行确认通过并提交**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.match.*"`
Expected: PASS。

```bash
git add android
git commit -m "feat(m2): add timestamp parser and candidate matcher"
```

### Task 10: 波形对齐算法与置信分级

**Files:**
- Create: `.../domain/align/Fft.kt`
- Create: `.../domain/align/Aligner.kt`
- Create: `.../domain/align/AlignResult.kt`
- Create: `.../domain/align/AlignUseCase.kt`
- Test: `android/app/src/test/java/com/mixva/app/domain/align/AlignUseCaseTest.kt`

- [ ] **Step 1: 写失败测试（合成信号回归，验证 H）**

`AlignResult.kt`：

```kotlin
package com.mixva.app.domain.align

enum class AlignGrade { HIGH, MEDIUM, LOW }

data class AlignResult(val offsetMs: Int, val confidence: Double, val grade: AlignGrade)
```

`AlignUseCaseTest.kt`：

```kotlin
package com.mixva.app.domain.align

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class AlignUseCaseTest {
    private val use = AlignUseCase(maxLagMs = 500)

    private fun noise(n: Int, seed: Long = 7L): ShortArray {
        val r = java.util.Random(seed)
        return ShortArray(n) { (r.nextInt(4000) - 2000).toShort() }
    }

    @Test fun `positive offset detected within 5ms`() {
        val sr = 16000
        val ref = noise(sr * 2)
        val mic = ref.copyOfRange(1920, ref.size)
        val r = use.align(ref, mic, sr)
        assertTrue("offset=${r.offsetMs}", abs(r.offsetMs - 120) <= 5)
        assertEquals(AlignGrade.HIGH, r.grade)
    }

    @Test fun `negative offset detected within 5ms`() {
        val sr = 16000
        val ref = noise(sr * 2)
        val mic = ShortArray(1280) + ref
        val r = use.align(ref, mic, sr)
        assertTrue("offset=${r.offsetMs}", abs(r.offsetMs + 80) <= 5)
        assertEquals(AlignGrade.HIGH, r.grade)
    }

    @Test fun `fractional millisecond offset still within 5ms`() {
        val sr = 16000
        val ref = noise(sr * 2)
        val mic = ref.copyOfRange(1837, ref.size)
        val r = use.align(ref, mic, sr)
        assertTrue("offset=${r.offsetMs}", abs(r.offsetMs - 115) <= 5)
    }

    @Test fun `unrelated signals grade low`() {
        val sr = 16000
        val r = use.align(noise(sr, 1), noise(sr, 2), sr)
        assertTrue("conf=${r.confidence}", r.confidence < 0.55)
        assertEquals(AlignGrade.LOW, r.grade)
    }

    @Test fun `confidence grading thresholds`() {
        assertEquals(AlignGrade.HIGH, AlignGrade.of(0.80))
        assertEquals(AlignGrade.MEDIUM, AlignGrade.of(0.55))
        assertEquals(AlignGrade.LOW, AlignGrade.of(0.5499))
    }
}
```

- [ ] **Step 2: 运行确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.align.AlignUseCaseTest"`
Expected: FAIL（类未定义）。

- [ ] **Step 3: 实现 FFT**

`.../domain/align/Fft.kt`：

```kotlin
package com.mixva.app.domain.align

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** 原地 radix-2 FFT，长度必须为 2 的幂。 */
object Fft {
    fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var curR = 1.0; var curI = 0.0
                val half = len shr 1
                for (k in 0 until half) {
                    val uR = re[i + k]; val uI = im[i + k]
                    val vR = re[i + k + half] * curR - im[i + k + half] * curI
                    val vI = re[i + k + half] * curI + im[i + k + half] * curR
                    re[i + k] = uR + vR; im[i + k] = uI + vI
                    re[i + k + half] = uR - vR; im[i + k + half] = uI - vI
                    val nR = curR * wr - curI * wi
                    curI = curR * wi + curI * wr
                    curR = nR
                }
                i += len
            }
            len = len shl 1
        }
    }

    fun ifft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        for (i in 0 until n) im[i] = -im[i]
        fft(re, im)
        for (i in 0 until n) {
            re[i] /= n
            im[i] = -im[i] / n
        }
    }
}
```

- [ ] **Step 4: 实现 Aligner**

`.../domain/align/Aligner.kt`：

```kotlin
package com.mixva.app.domain.align

import kotlin.math.abs
import kotlin.math.sqrt

object Aligner {
    /** 返回 lag：满足 ref[i] ≈ mic[i - lag]；正=内录晚开始。粗定位按重叠能量归一化。 */
    fun bestLagSamples(ref: DoubleArray, mic: DoubleArray, maxLag: Int): Int {
        val n = nextPow2(ref.size + mic.size)
        val ar = DoubleArray(n); val ai = DoubleArray(n)
        val br = DoubleArray(n); val bi = DoubleArray(n)
        val ma = mean(ref); val mb = mean(mic)
        for (i in ref.indices) ar[i] = ref[i] - ma
        for (i in mic.indices) br[i] = mic[i] - mb
        val prefA = prefixEnergy(ar, ref.size)
        val prefB = prefixEnergy(br, mic.size)
        Fft.fft(ar, ai)
        Fft.fft(br, bi)
        val cr = DoubleArray(n); val ci = DoubleArray(n)
        for (i in 0 until n) {
            cr[i] = ar[i] * br[i] + ai[i] * bi[i]
            ci[i] = ai[i] * br[i] - ar[i] * bi[i]
        }
        Fft.ifft(cr, ci)
        var best = 0; var bestVal = -Double.MAX_VALUE
        for (k in 0 until n) {
            val lag = if (k > n / 2) k - n else k
            if (abs(lag) > maxLag) continue
            val start = maxOf(0, lag)
            val end = minOf(ref.size, mic.size + lag)
            if (end - start < 32) continue
            val eA = prefA[end] - prefA[start]
            val eB = prefB[end - lag] - prefB[start - lag]
            if (eA <= 0.0 || eB <= 0.0) continue
            val norm = cr[k] / sqrt(eA * eB)
            if (norm > bestVal) { bestVal = norm; best = lag }
        }
        return best
    }

    private fun prefixEnergy(x: DoubleArray, len: Int): DoubleArray {
        val p = DoubleArray(len + 1)
        for (i in 0 until len) p[i + 1] = p[i] + x[i] * x[i]
        return p
    }

    fun bestLagInRange(ref: DoubleArray, mic: DoubleArray, lo: Int, hi: Int): Int {
        var best = lo; var bestVal = -Double.MAX_VALUE
        for (lag in lo..hi) {
            val v = ncc(ref, mic, lag)
            if (v > bestVal) { bestVal = v; best = lag }
        }
        return best
    }

    fun ncc(ref: DoubleArray, mic: DoubleArray, lag: Int): Double {
        val start = maxOf(0, lag)
        val end = minOf(ref.size, mic.size + lag)
        if (end - start < 32) return 0.0
        var sAB = 0.0; var sAA = 0.0; var sBB = 0.0
        for (i in start until end) {
            val x = ref[i]; val y = mic[i - lag]
            sAB += x * y; sAA += x * x; sBB += y * y
        }
        if (sAA == 0.0 || sBB == 0.0) return 0.0
        return (sAB / sqrt(sAA * sBB)).coerceIn(0.0, 1.0)
    }

    fun downsample(x: DoubleArray, factor: Int): DoubleArray {
        val out = DoubleArray(x.size / factor)
        for (i in out.indices) {
            var s = 0.0
            for (k in 0 until factor) s += x[i * factor + k]
            out[i] = s / factor
        }
        return out
    }

    private fun mean(x: DoubleArray): Double = if (x.isEmpty()) 0.0 else x.sum() / x.size

    private fun nextPow2(x: Int): Int {
        var p = 1
        while (p < x) p = p shl 1
        return p
    }
}
```

- [ ] **Step 5: 实现 AlignUseCase 与分级**

`.../domain/align/AlignUseCase.kt`：

```kotlin
package com.mixva.app.domain.align

import kotlin.math.roundToInt

class AlignUseCase(
    private val maxLagMs: Int = 90_000,
    private val coarseHz: Int = 1000
) {
    fun align(refSamples: ShortArray, micSamples: ShortArray, sampleRate: Int): AlignResult {
        require(sampleRate > 0 && sampleRate % coarseHz == 0) { "sampleRate must be a multiple of $coarseHz" }
        val factor = sampleRate / coarseHz
        val ref = DoubleArray(refSamples.size) { refSamples[it].toDouble() }
        val mic = DoubleArray(micSamples.size) { micSamples[it].toDouble() }
        val maxLagCoarse = maxLagMs * coarseHz / 1000
        val coarse = Aligner.bestLagSamples(
            Aligner.downsample(ref, factor),
            Aligner.downsample(mic, factor),
            maxLagCoarse
        )
        val center = coarse * factor
        val radius = factor * 4
        val lag = Aligner.bestLagInRange(ref, mic, center - radius, center + radius)
        val confidence = Aligner.ncc(ref, mic, lag)
        val offsetMs = (lag.toDouble() * 1000.0 / sampleRate).roundToInt()
        return AlignResult(offsetMs, confidence, AlignGrade.of(confidence))
    }
}
```

> 边界归属：`abs(offset) ≥ 视频时长`、源视频无音轨、PCM 解码失败等判定在 Chunk 3 的对齐协调层处理；本 Task 只负责纯算法（两段 PCM → offset/confidence/grade）。解码窗口（默认 ±90s，即 `maxLagMs`）由协调层在调用前裁好传入；窗口内无可对齐重叠时本算法返回 LOW/置信≈0，协调层须映射为「无可对齐重叠」而非采信 `offsetMs=0`。

把 `AlignResult.kt` 中的分级补成：

```kotlin
package com.mixva.app.domain.align

enum class AlignGrade {
    HIGH, MEDIUM, LOW;

    companion object {
        fun of(confidence: Double): AlignGrade = when {
            confidence >= 0.80 -> HIGH
            confidence >= 0.55 -> MEDIUM
            else -> LOW
        }
    }
}

data class AlignResult(val offsetMs: Int, val confidence: Double, val grade: AlignGrade)
```

- [ ] **Step 6: 运行确认通过**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.align.*"`
Expected: PASS（5 个用例：正/负偏移误差 ≤ ±5ms、亚毫秒偏移、无关信号 LOW、阈值边界）。

- [ ] **Step 7: 全量回归并提交**

Run: `cd android && ./gradlew :app:testDebugUnitTest`
Expected: PASS。

```bash
git add android
git commit -m "feat(m2): add fft cross-correlation aligner with grade thresholds"
```

---

## Chunk 2b: M2 音视频流水线 + 导出编排（验证 L/M/Q）

**产出：** `MediaPort`/`PcmPort` 接口、换轨命令构建（正/负偏移）、失败可重试分类、导出产物校验、FFmpegKit 实现与 PCM 提取。命令构建、命名、分类、编排均可单测；`ExportWorker`（unique work + 重试 + 进度）在 Chunk 4 装配，真实 FFmpeg 执行与 Worker 集成届时真机验证。

### Task 11: MediaPort 接口 + 命令构建 + 重试分类 + 导出编排

**Files:**
- Create: `.../domain/media/MediaPort.kt`
- Create: `.../domain/media/PcmPort.kt`
- Create: `.../domain/export/ExportCommand.kt`
- Create: `.../domain/export/RetryClassifier.kt`
- Create: `.../domain/export/ExportOutcome.kt`
- Create: `.../domain/export/ExportUseCase.kt`
- Test: `android/app/src/test/java/com/mixva/app/domain/export/ExportCommandTest.kt`
- Test: `android/app/src/test/java/com/mixva/app/domain/export/RetryClassifierTest.kt`
- Test: `android/app/src/test/java/com/mixva/app/domain/export/ExportUseCaseTest.kt`

- [ ] **Step 1: 写失败测试（命令与命名）**

`ExportCommandTest.kt`：

```kotlin
package com.mixva.app.domain.export

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class ExportCommandTest {
    @Test fun `zero offset pads audio`() {
        val c = ExportCommand.build("v.mp4", "m.wav", 0, 10_000, "/o.mp4")
        assertTrue(c.containsAll(listOf("-c:v", "copy", "-c:a", "aac", "-b:a", "320k")))
        assertEquals("apad", c[c.indexOf("-af") + 1])
        assertEquals("10.000", c[c.indexOf("-t") + 1])
        assertFalse(c.contains("-shortest"))
    }

    @Test fun `positive offset uses adelay`() {
        val c = ExportCommand.build("v.mp4", "m.wav", 12486, 10_000, "/o.mp4")
        assertEquals("adelay=12486:all=1,apad", c[c.indexOf("-af") + 1])
    }

    @Test fun `negative offset seeks mic before input`() {
        val c = ExportCommand.build("v.mp4", "m.wav", -800, 10_000, "/o.mp4")
        val ssAt = c.indexOf("-ss")
        assertTrue(ssAt > 0)
        assertEquals("0.800", c[ssAt + 1])
        assertTrue(ssAt < c.indexOf("m.wav"))
        assertEquals("apad", c[c.indexOf("-af") + 1])
    }

    @Test fun `file name encodes sign and abs offset`() {
        assertEquals("VID_1_mic_p0ms.mp4", ExportCommand.fileName("VID_1", 0))
        assertEquals("VID_1_mic_p12486ms.mp4", ExportCommand.fileName("VID_1", 12486))
        assertEquals("VID_1_mic_n800ms.mp4", ExportCommand.fileName("VID_1", -800))
    }

    @Test fun `command string quotes args with spaces`() {
        val s = ExportCommand.toCommandString(listOf("-i", "/a b/v.mp4", "-y"))
        assertEquals("'-i' '/a b/v.mp4' '-y'", s)
    }
}
```

- [ ] **Step 2: 运行确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.export.ExportCommandTest"`
Expected: FAIL（类未定义）。

- [ ] **Step 3: 实现命令构建**

`.../domain/export/ExportCommand.kt`：

```kotlin
package com.mixva.app.domain.export

import kotlin.math.abs
import java.util.Locale

object ExportCommand {
    fun fileName(videoBase: String, offsetMs: Int): String {
        val sign = if (offsetMs < 0) "n" else "p"
        return "${videoBase}_mic_$sign${abs(offsetMs)}ms.mp4"
    }

    fun build(video: String, mic: String, offsetMs: Int, durationMs: Long, out: String): List<String> {
        val seconds = String.format(Locale.US, "%.3f", durationMs / 1000.0)
        val af = if (offsetMs > 0) "adelay=$offsetMs:all=1,apad" else "apad"
        val cmd = mutableListOf("-y", "-i", video)
        if (offsetMs < 0) {
            cmd += "-ss"
            cmd += String.format(Locale.US, "%.3f", abs(offsetMs) / 1000.0)
        }
        cmd += listOf("-i", mic, "-map", "0:v:0", "-map", "1:a:0",
            "-c:v", "copy", "-c:a", "aac", "-b:a", "320k", "-ar", "48000", "-ac", "2",
            "-af", af, "-t", seconds, out)
        return cmd
    }

    fun toCommandString(args: List<String>): String = args.joinToString(" ") { "'${it.replace("'", "'\\''")}'" }
}
```

- [ ] **Step 4: 运行确认通过**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.export.ExportCommandTest"`
Expected: PASS（5 个用例）。

- [ ] **Step 5: 写失败测试（重试分类）**

`RetryClassifierTest.kt`：

```kotlin
package com.mixva.app.domain.export

import org.junit.Assert.*
import org.junit.Test

class RetryClassifierTest {
    @Test fun `io and space are retryable`() {
        assertTrue(RetryClassifier.isRetryable("Input/output error"))
        assertTrue(RetryClassifier.isRetryable("No space left on device"))
        assertTrue(RetryClassifier.isRetryable("Permission denied on uri"))
    }

    @Test fun `codec and argument errors are not retryable`() {
        assertFalse(RetryClassifier.isRetryable("Unknown encoder 'x'"))
        assertFalse(RetryClassifier.isRetryable("Invalid argument"))
        assertFalse(RetryClassifier.isRetryable("No such file or directory"))
        assertFalse(RetryClassifier.isRetryable("Invalid data found when processing input"))
        assertFalse(RetryClassifier.isRetryable("corrupt input"))
        assertFalse(RetryClassifier.isRetryable("moov atom not found"))
    }

    @Test fun `unknown error defaults to retryable`() {
        assertTrue(RetryClassifier.isRetryable("something odd happened"))
    }
}
```

- [ ] **Step 6: 实现分类与接口**

`.../domain/export/RetryClassifier.kt`：

```kotlin
package com.mixva.app.domain.export

object RetryClassifier {
    private val nonRetryable = listOf(
        "Unknown encoder", "Invalid argument", "No such file or directory",
        "Decoder not found", "Unsupported codec",
        "Invalid data", "corrupt", "moov atom not found"
    )
    fun isRetryable(message: String): Boolean = nonRetryable.none { message.contains(it, ignoreCase = true) }
}
```

`.../domain/media/MediaPort.kt`：

```kotlin
package com.mixva.app.domain.media

data class MediaResult(val ok: Boolean, val error: String? = null, val retryable: Boolean = false)
data class ProbeInfo(val durationMs: Long, val hasAudio: Boolean)

interface MediaPort {
    suspend fun run(args: List<String>, durationMs: Long = 0, onProgress: (Int) -> Unit = {}): MediaResult
    suspend fun probe(path: String): ProbeInfo?
}
```

`.../domain/media/PcmPort.kt`：

```kotlin
package com.mixva.app.domain.media

interface PcmPort {
    /** 解码 [startMs, endMs) 为 16kHz 单声道 16-bit PCM。 */
    suspend fun extract(path: String, startMs: Long, endMs: Long): ShortArray?
    suspend fun hasAudio(path: String): Boolean
}
```

`.../domain/export/ExportOutcome.kt`：

```kotlin
package com.mixva.app.domain.export

sealed interface ExportOutcome {
    data class Exported(val path: String) : ExportOutcome
    data class Failed(val message: String, val retryable: Boolean) : ExportOutcome
}
```

- [ ] **Step 7: 写失败测试（编排与产物校验）**

`ExportUseCaseTest.kt`：

```kotlin
package com.mixva.app.domain.export

import com.mixva.app.domain.media.MediaPort
import com.mixva.app.domain.media.MediaResult
import com.mixva.app.domain.media.ProbeInfo
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ExportUseCaseTest {
    private class FakeMedia : MediaPort {
        var result = MediaResult(true)
        var probeInfo: ProbeInfo? = ProbeInfo(10_000, true)
        val commands = mutableListOf<List<String>>()
        override suspend fun run(args: List<String>, durationMs: Long, onProgress: (Int) -> Unit): MediaResult {
            commands += args; onProgress(50); return result
        }
        override suspend fun probe(path: String): ProbeInfo? = probeInfo
    }

    private fun input(offset: Int = 0) = ExportInput(
        recordId = 1, videoPath = "/v.mp4", micPath = "/m.wav",
        offsetMs = offset, durationMs = 10_000, videoBaseName = "VID_1"
    )

    @Test fun `success writes expected output path`() = runTest {
        val media = FakeMedia()
        val out = ExportUseCase(media, "/out").export(input(12486)) {}
        assertTrue(out is ExportOutcome.Exported)
        assertEquals("/out/VID_1_mic_p12486ms.mp4", (out as ExportOutcome.Exported).path)
        assertEquals("adelay=12486:all=1,apad", media.commands.single().let { it[it.indexOf("-af") + 1] })
    }

    @Test fun `ffmpeg failure is classified`() = runTest {
        val media = FakeMedia().apply { result = MediaResult(false, "No space left on device", true) }
        val out = ExportUseCase(media, "/out").export(input()) {}
        assertTrue(out is ExportOutcome.Failed)
        assertTrue((out as ExportOutcome.Failed).retryable)
    }

    @Test fun `probe mismatch fails validation`() = runTest {
        val media = FakeMedia().apply { probeInfo = null }
        val out = ExportUseCase(media, "/out").export(input()) {}
        assertTrue(out is ExportOutcome.Failed)
        assertTrue((out as ExportOutcome.Failed).retryable)
    }
}
```

- [ ] **Step 8: 实现导出编排**

`.../domain/export/ExportUseCase.kt`：

```kotlin
package com.mixva.app.domain.export

import com.mixva.app.domain.media.MediaPort
import kotlin.math.abs

data class ExportInput(
    val recordId: Long, val videoPath: String, val micPath: String,
    val offsetMs: Int, val durationMs: Long, val videoBaseName: String
)

class ExportUseCase(private val media: MediaPort, private val outputDir: String) {
    suspend fun export(input: ExportInput, onProgress: (Int) -> Unit): ExportOutcome {
        val name = ExportCommand.fileName(input.videoBaseName, input.offsetMs)
        val out = "$outputDir/$name"
        val args = ExportCommand.build(input.videoPath, input.micPath, input.offsetMs, input.durationMs, out)
        val r = media.run(args, input.durationMs, onProgress)
        if (!r.ok) return ExportOutcome.Failed(r.error ?: "export failed", r.retryable)
        val probe = media.probe(out)
        if (probe == null || probe.durationMs <= 0 || abs(probe.durationMs - input.durationMs) > 1500) {
            return ExportOutcome.Failed("output validation failed", retryable = true)
        }
        return ExportOutcome.Exported(out)
    }
}
```

- [ ] **Step 9: 运行确认通过并提交**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.export.*"`
Expected: PASS（11 个用例）。

```bash
git add android
git commit -m "feat(m2): add export command builder, retry classifier and orchestration"
```

### Task 12: FFmpegKit 实现 + PCM 提取

**Files:**
- Modify: `android/app/build.gradle.kts`（依赖）
- Create: `.../media/FfmpegMediaEngine.kt`
- Create: `.../media/RawPcmExtractor.kt`
- Test: 无（真实 FFmpeg 在装配后真机验证）

- [ ] **Step 1: 加依赖**

`app/libs/` 放入 `ffmpeg-kit-session-6.0-2.aar`、`ffmpeg-kit-6.0-2.aar`、`ffmpeg-kit-full-6.0-2.aar`（`full` 依赖基础 `ffmpeg-kit`，基础包再依赖 `session`；只放 full 会缺 `FFmpegKit/ReturnCode/FFprobeKit` 类）。`app/build.gradle.kts` dependencies 追加：

```kotlin
implementation(files("libs/ffmpeg-kit-session-6.0-2.aar"))
implementation(files("libs/ffmpeg-kit-6.0-2.aar"))
implementation(files("libs/ffmpeg-kit-full-6.0-2.aar"))
implementation("androidx.work:work-runtime-ktx:2.9.1")
implementation("androidx.media3:media3-exoplayer:1.4.1")
implementation("androidx.media3:media3-ui:1.4.1")
```

- [ ] **Step 2: 实现 FFmpeg 封装**

`.../media/FfmpegMediaEngine.kt`：

```kotlin
package com.mixva.app.media

import android.content.Context
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import com.mixva.app.domain.export.RetryClassifier
import com.mixva.app.domain.media.MediaPort
import com.mixva.app.domain.media.MediaResult
import com.mixva.app.domain.media.ProbeInfo
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class FfmpegMediaEngine(@Suppress("unused") private val context: Context) : MediaPort {
    override suspend fun run(args: List<String>, durationMs: Long, onProgress: (Int) -> Unit): MediaResult =
        suspendCancellableCoroutine { cont ->
            val session = FFmpegKit.executeWithArgumentsAsync(args.toTypedArray(), { s ->
                val code = s.returnCode
                if (ReturnCode.isSuccess(code)) {
                    if (cont.isActive) cont.resume(MediaResult(true))
                } else {
                    val msg = s.failStackTrace ?: s.output ?: "ffmpeg failed"
                    if (cont.isActive) cont.resume(MediaResult(false, msg, RetryClassifier.isRetryable(msg)))
                }
            }, { _ -> }, { stat ->
                val pct = if (durationMs > 0) (stat.time * 100 / durationMs).coerceIn(0, 99).toInt() else 0
                if (cont.isActive) onProgress(pct)
            })
            cont.invokeOnCancellation { FFmpegKit.cancel(session.sessionId) }
        }

    override suspend fun probe(path: String): ProbeInfo? = suspendCancellableCoroutine { cont ->
        FFprobeKit.getMediaInformationAsync(path) { session ->
            val info = session.mediaInformation
            val duration = info?.duration?.toDoubleOrNull()?.let { (it * 1000).toLong() } ?: 0L
            val hasAudio = info?.streams?.any { it.type == "audio" } == true
            val result = if (info == null) null else ProbeInfo(duration, hasAudio)
            if (cont.isActive) cont.resume(result)
        }
    }
}
```

`.../media/RawPcmExtractor.kt`：

```kotlin
package com.mixva.app.media

import com.mixva.app.domain.media.MediaPort
import com.mixva.app.domain.media.PcmPort
import java.io.File
import java.util.Locale

class RawPcmExtractor(private val media: MediaPort, private val cacheDir: File) : PcmPort {
    override suspend fun hasAudio(path: String): Boolean = media.probe(path)?.hasAudio == true

    override suspend fun extract(path: String, startMs: Long, endMs: Long): ShortArray? {
        val out = File(cacheDir, "pcm_${System.nanoTime()}.raw")
        val args = mutableListOf("-y", "-ss", String.format(Locale.US, "%.3f", startMs / 1000.0), "-i", path,
            "-t", String.format(Locale.US, "%.3f", (endMs - startMs) / 1000.0),
            "-ac", "1", "-ar", "16000", "-f", "s16le", out.absolutePath)
        return try {
            if (!media.run(args, endMs - startMs).ok) return null
            val bytes = out.readBytes()
            ShortArray(bytes.size / 2) { i ->
                ((bytes[i * 2].toInt() and 0xFF) or (bytes[i * 2 + 1].toInt() shl 8)).toShort()
            }
        } finally {
            out.delete()
        }
    }
}
```

- [ ] **Step 3: 编译**

Run: `cd android && ./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL。

> `ExportWorker` 与 `MixVaApp.container` 装配（`pathResolver`、`RecordRepository.markExported`/`setExportProgress`、work 入队）依赖后续里程碑组件，放到 Chunk 4 的装配 Task 实现，避免本 Chunk 引用未定义符号导致编译失败。Task 11 单测已覆盖命令/编排/校验；真实 FFmpeg 执行与 L/M/Q 手工回归在 Chunk 4 装配后执行。

- [ ] **Step 4: 提交**

```bash
git add android
git commit -m "feat(m2): add ffmpeg media engine and pcm extractor"
```

---

## Chunk 3: M2b 对齐协调层 + 三档试听（验证 K/R）

**产出：** `AlignCoordinator` 组装 PCM 提取与对齐并处理边界（无音轨/解码失败/不重叠/低置信精修），`PreviewUseCase` 生成原声/内录/混合三份短片段，`PreviewController` 做 300ms 防抖重建，`Media3PreviewPlayer` 播放。协调层、命令、防抖均可单测；播放器在真机验证。

### Task 13: 对齐协调层与边界处理

**Files:**
- Create: `.../domain/align/AlignPort.kt`
- Create: `.../domain/align/AlignOutcome.kt`
- Create: `.../domain/align/AlignCoordinator.kt`
- Modify: `.../domain/align/AlignUseCase.kt`（实现 `AlignPort`）
- Test: `android/app/src/test/java/com/mixva/app/domain/align/AlignCoordinatorTest.kt`

- [ ] **Step 1: 定义端口与结果，改造 AlignUseCase**

`.../domain/align/AlignPort.kt`：

```kotlin
package com.mixva.app.domain.align

interface AlignPort {
    fun align(refSamples: ShortArray, micSamples: ShortArray, sampleRate: Int): AlignResult
}
```

把 `AlignUseCase` 声明改为 `class AlignUseCase(...) : AlignPort`，`align` 加 `override`，并 `import com.mixva.app.domain.align.AlignPort`（同包可省略）。

`.../domain/align/AlignOutcome.kt`：

```kotlin
package com.mixva.app.domain.align

sealed interface AlignOutcome {
    data class Ok(val offsetMs: Int, val confidence: Double, val grade: AlignGrade) : AlignOutcome
    data class NeedsRefine(val offsetMs: Int, val confidence: Double) : AlignOutcome
    data object NoOverlap : AlignOutcome
    data object NoVideoAudio : AlignOutcome
    data object DecodeFailed : AlignOutcome
}
```

- [ ] **Step 2: 写失败测试**

`AlignCoordinatorTest.kt`：

```kotlin
package com.mixva.app.domain.align

import com.mixva.app.domain.media.PcmPort
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AlignCoordinatorTest {
    private class FakePcm(
        var videoAudio: Boolean = true,
        var ref: ShortArray? = ShortArray(16_000) { 1 },
        var mic: ShortArray? = ShortArray(16_000) { 1 }
    ) : PcmPort {
        override suspend fun extract(path: String, startMs: Long, endMs: Long): ShortArray? =
            if (path.startsWith("v")) ref else mic
        override suspend fun hasAudio(path: String): Boolean = videoAudio
    }

    private class FakeAligner(var result: AlignResult) : AlignPort {
        override fun align(refSamples: ShortArray, micSamples: ShortArray, sampleRate: Int) = result
    }

    private fun coord(pcm: PcmPort, a: AlignPort) = AlignCoordinator(pcm, a)

    @Test fun `high confidence is ok`() = runTest {
        val out = coord(FakePcm(), FakeAligner(AlignResult(120, 0.9, AlignGrade.HIGH)))
            .align("v.mp4", "m.wav", 10_000)
        assertEquals(AlignOutcome.Ok(120, 0.9, AlignGrade.HIGH), out)
    }

    @Test fun `low confidence needs refine`() = runTest {
        val out = coord(FakePcm(), FakeAligner(AlignResult(50, 0.4, AlignGrade.LOW)))
            .align("v.mp4", "m.wav", 10_000)
        assertTrue(out is AlignOutcome.NeedsRefine)
    }

    @Test fun `uncorrelated signals reported no overlap`() = runTest {
        val out = coord(FakePcm(), FakeAligner(AlignResult(0, 0.01, AlignGrade.LOW)))
            .align("v.mp4", "m.wav", 10_000)
        assertEquals(AlignOutcome.NoOverlap, out)
    }

    @Test fun `mic decode failure reported`() = runTest {
        val out = coord(FakePcm(mic = null), FakeAligner(AlignResult(0, 0.9, AlignGrade.HIGH)))
            .align("v.mp4", "m.wav", 10_000)
        assertEquals(AlignOutcome.DecodeFailed, out)
    }

    @Test fun `no video audio reports no video audio`() = runTest {
        val out = coord(FakePcm(videoAudio = false), FakeAligner(AlignResult(0, 0.9, AlignGrade.HIGH)))
            .align("v.mp4", "m.wav", 10_000)
        assertEquals(AlignOutcome.NoVideoAudio, out)
    }

    @Test fun `decode failure reported`() = runTest {
        val out = coord(FakePcm(ref = null), FakeAligner(AlignResult(0, 0.9, AlignGrade.HIGH)))
            .align("v.mp4", "m.wav", 10_000)
        assertEquals(AlignOutcome.DecodeFailed, out)
    }

    @Test fun `offset beyond duration is no overlap`() = runTest {
        val out = coord(FakePcm(), FakeAligner(AlignResult(12_000, 0.9, AlignGrade.HIGH)))
            .align("v.mp4", "m.wav", 10_000)
        assertEquals(AlignOutcome.NoOverlap, out)
    }
}
```

- [ ] **Step 3: 运行确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.align.AlignCoordinatorTest"`
Expected: FAIL（类未定义）。

- [ ] **Step 4: 实现协调层**

`.../domain/align/AlignCoordinator.kt`：

```kotlin
package com.mixva.app.domain.align

import com.mixva.app.domain.media.PcmPort
import kotlin.math.abs

class AlignCoordinator(
    private val pcm: PcmPort,
    private val aligner: AlignPort,
    private val sampleRate: Int = 16_000,
    private val windowMs: Long = 90_000
) {
    suspend fun align(videoPath: String, micPath: String, durationMs: Long): AlignOutcome {
        if (!pcm.hasAudio(videoPath)) return AlignOutcome.NoVideoAudio
        val ref = pcm.extract(videoPath, 0, minOf(durationMs, windowMs)) ?: return AlignOutcome.DecodeFailed
        val mic = pcm.extract(micPath, 0, windowMs * 2) ?: return AlignOutcome.DecodeFailed
        if (ref.isEmpty() || mic.isEmpty()) return AlignOutcome.DecodeFailed
        val r = aligner.align(ref, mic, sampleRate)
        if (abs(r.offsetMs.toLong()) >= durationMs) return AlignOutcome.NoOverlap
        if (r.confidence < MIN_CONFIDENCE) return AlignOutcome.NoOverlap
        return if (r.confidence < REFINE_THRESHOLD) AlignOutcome.NeedsRefine(r.offsetMs, r.confidence)
        else AlignOutcome.Ok(r.offsetMs, r.confidence, r.grade)
    }

    companion object {
        const val REFINE_THRESHOLD = 0.55
        const val MIN_CONFIDENCE = 0.05
    }
}
```

> `NoVideoAudio` 由 UI 映射为「offset=0 + 进入波形精修」（R 路径）；`NoOverlap` 提示「内录与视频时间不重叠」。`MIN_CONFIDENCE` 以下视为窗口内无可对齐重叠，不采信 `offsetMs=0`。

- [ ] **Step 5: 运行通过并提交**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.align.*"`
Expected: PASS。

```bash
git add android
git commit -m "feat(m2): add align coordinator with boundary handling"
```

### Task 14: 三档试听片段生成

**Files:**
- Create: `.../domain/preview/PreviewCommand.kt`
- Create: `.../domain/preview/PreviewClips.kt`
- Create: `.../domain/preview/PreviewUseCase.kt`
- Test: `android/app/src/test/java/com/mixva/app/domain/preview/PreviewUseCaseTest.kt`

- [ ] **Step 1: 写失败测试**

`PreviewUseCaseTest.kt`：

```kotlin
package com.mixva.app.domain.preview

import com.mixva.app.domain.media.MediaPort
import com.mixva.app.domain.media.MediaResult
import com.mixva.app.domain.media.ProbeInfo
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PreviewUseCaseTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeMedia : MediaPort {
        val commands = mutableListOf<List<String>>()
        var ok = true
        override suspend fun run(args: List<String>, durationMs: Long, onProgress: (Int) -> Unit): MediaResult {
            commands += args; return MediaResult(ok)
        }
        override suspend fun probe(path: String): ProbeInfo? = ProbeInfo(10_000, true)
    }

    @Test fun `builds three clips`() = runTest {
        val media = FakeMedia()
        val clips = PreviewUseCase(media, tmp.root).build("v.mp4", "m.wav", 120, 5_000, 12)
        assertNotNull(clips)
        assertTrue(clips!!.original.endsWith("original.m4a"))
        assertTrue(clips.mic.endsWith("mic.m4a"))
        assertTrue(clips.mixed.endsWith("mixed.m4a"))
        assertEquals(3, media.commands.size)
        assertTrue(media.commands[2].contains("amix=inputs=2:duration=longest"))
        val mixed = media.commands[2]
        assertEquals("5.000", mixed[2])
        assertEquals("4.880", mixed[6])
    }

    @Test fun `returns null when any command fails`() = runTest {
        val media = FakeMedia().apply { ok = false }
        assertNull(PreviewUseCase(media, tmp.root).build("v.mp4", "m.wav", 0, 0, 12))
    }
}
```

- [ ] **Step 2: 运行确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.preview.PreviewUseCaseTest"`
Expected: FAIL（类未定义）。

- [ ] **Step 3: 实现命令与编排**

`.../domain/preview/PreviewCommand.kt`：

```kotlin
package com.mixva.app.domain.preview

import java.util.Locale

object PreviewCommand {
    private fun sec(ms: Long) = String.format(Locale.US, "%.3f", ms / 1000.0)

    fun original(video: String, startMs: Long, seconds: Int, out: String): List<String> =
        listOf("-y", "-ss", sec(startMs), "-i", video, "-t", seconds.toString(),
            "-map", "0:a:0?", "-c:a", "aac", "-b:a", "192k", out)

    fun mic(mic: String, startMs: Long, seconds: Int, out: String): List<String> =
        listOf("-y", "-ss", sec(startMs), "-i", mic, "-t", seconds.toString(),
            "-map", "0:a:0?", "-c:a", "aac", "-b:a", "192k", out)

    fun mixed(video: String, mic: String, videoStartMs: Long, micStartMs: Long, seconds: Int, out: String): List<String> =
        listOf("-y", "-ss", sec(videoStartMs), "-i", video, "-ss", sec(micStartMs), "-i", mic,
            "-t", seconds.toString(), "-filter_complex", "[0:a][1:a]amix=inputs=2:duration=longest",
            "-c:a", "aac", "-b:a", "192k", out)
}
```

`.../domain/preview/PreviewClips.kt`：

```kotlin
package com.mixva.app.domain.preview

data class PreviewClips(val original: String, val mic: String, val mixed: String)
```

`.../domain/preview/PreviewUseCase.kt`：

```kotlin
package com.mixva.app.domain.preview

import com.mixva.app.domain.media.MediaPort
import java.io.File

class PreviewUseCase(private val media: MediaPort, private val cacheDir: File) {
    suspend fun build(video: String, mic: String, offsetMs: Int, startMs: Long, seconds: Int = 12): PreviewClips? {
        val dir = File(cacheDir, "preview").apply { mkdirs() }
        val o = File(dir, "original.m4a").absolutePath
        val m = File(dir, "mic.m4a").absolutePath
        val x = File(dir, "mixed.m4a").absolutePath
        val micStart = (startMs - offsetMs).coerceAtLeast(0)
        if (!media.run(PreviewCommand.original(video, startMs, seconds, o)).ok) return null
        if (!media.run(PreviewCommand.mic(mic, micStart, seconds, m)).ok) return null
        if (!media.run(PreviewCommand.mixed(video, mic, startMs, micStart, seconds, x)).ok) return null
        return PreviewClips(o, m, x)
    }

    fun clear() {
        File(cacheDir, "preview").listFiles()?.forEach { it.delete() }
    }
}
```

- [ ] **Step 4: 运行通过并提交**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.preview.*"`
Expected: PASS（2 个用例）。

```bash
git add android
git commit -m "feat(m2): add three-track preview clip builder"
```

### Task 15: 防抖重建 + Media3 播放器

**Files:**
- Create: `.../domain/preview/PreviewController.kt`
- Create: `.../media/Media3PreviewPlayer.kt`
- Test: `android/app/src/test/java/com/mixva/app/domain/preview/PreviewControllerTest.kt`

- [ ] **Step 1: 写失败测试（防抖）**

`PreviewControllerTest.kt`：

```kotlin
package com.mixva.app.domain.preview

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PreviewControllerTest {
    @Test fun `debounces rapid offsets`() = runTest {
        val built = mutableListOf<Int>()
        val c = PreviewController(this) { built += it }
        c.onOffsetChanged(10)
        c.onOffsetChanged(20)
        c.onOffsetChanged(30)
        advanceTimeBy(299)
        assertTrue(built.isEmpty())
        advanceTimeBy(2)
        assertEquals(listOf(30), built)
    }
}
```

- [ ] **Step 2: 运行确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.preview.PreviewControllerTest"`
Expected: FAIL（类未定义）。

- [ ] **Step 3: 实现防抖与播放器**

`.../domain/preview/PreviewController.kt`：

```kotlin
package com.mixva.app.domain.preview

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class PreviewController(
    private val scope: CoroutineScope,
    private val debounceMs: Long = 300,
    private val onRebuild: (Int) -> Unit
) {
    private var job: Job? = null
    private var last = 0

    fun onOffsetChanged(offsetMs: Int) {
        last = offsetMs
        job?.cancel()
        job = scope.launch {
            delay(debounceMs)
            onRebuild(last)
        }
    }

    fun cancel() = job?.cancel()
}
```

`.../media/Media3PreviewPlayer.kt`：

```kotlin
package com.mixva.app.media

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.io.File

@OptIn(UnstableApi::class)
class Media3PreviewPlayer(context: Context) {
    private val player = ExoPlayer.Builder(context).build()

    fun play(path: String, positionMs: Long = 0) {
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(path))))
        player.prepare()
        player.seekTo(positionMs)
        player.playWhenReady = true
    }

    fun pause() = player.pause()

    fun release() = player.release()
}
```

- [ ] **Step 4: 运行通过并提交**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.preview.*"`
Expected: PASS。

```bash
git add android
git commit -m "feat(m2): add preview debounce controller and media3 player"
```

---

## Chunk 4a: M3 清理编排 + 发射器接口（验证 I/J/P/S）

**产出：** `CleanupStore` 端口（供真实 repo 实现）、`EmitterRepository` 接口与模型、`CleanupUseCase`（单事务删库+去重登记待删→删文件、已导出未保存置 purged、草稿删除、发射器勾选删除与失败入队、审计裁剪）。编排可单测；SAF 实现与发射器重试消费（S）在 Chunk 4b。

### Task 16: 发射器接口 + 清理端口 + 清理编排

**Files:**
- Create: `.../domain/emitter/EmitterRepository.kt`
- Create: `.../domain/cleanup/CleanupStore.kt`
- Create: `.../domain/cleanup/CleanupResult.kt`
- Create: `.../domain/cleanup/CleanupUseCase.kt`
- Test: `android/app/src/test/java/com/mixva/app/domain/cleanup/CleanupUseCaseTest.kt`

- [ ] **Step 1: 定义接口与模型**

`.../domain/emitter/EmitterRepository.kt`：

```kotlin
package com.mixva.app.domain.emitter

data class EmitterFile(val name: String, val uri: String, val sizeBytes: Long)
data class EmitterStats(val fileCount: Int, val usedBytes: Long)

interface EmitterRepository {
    /** 返回 null 表示未连接/不可读。 */
    suspend fun list(treeUri: String): List<EmitterFile>?
    suspend fun delete(uri: String): Boolean
    suspend fun stats(treeUri: String): EmitterStats?
}
```

`.../domain/cleanup/CleanupStore.kt`：

```kotlin
package com.mixva.app.domain.cleanup

import com.mixva.app.data.db.entity.CleanupRunEntity
import com.mixva.app.data.db.entity.PendingDeletionEntity
import com.mixva.app.data.db.entity.RecordEntity

data class PendingInsert(val recordId: Long?, val target: String, val uri: String)

interface CleanupStore {
    suspend fun savedOlderThan(cutoff: Long): List<RecordEntity>
    /** export_state='exported' AND save_state NOT IN ('saved','saving') AND local_uri IS NOT NULL。 */
    suspend fun exportedUnsavedOlderThan(cutoff: Long): List<RecordEntity>
    suspend fun draftsOlderThan(cutoff: Long): List<RecordEntity>
    suspend fun pendingPrivateFor(recordIds: Set<Long>): List<PendingDeletionEntity>
    suspend fun orphanPrivatePending(): List<PendingDeletionEntity>

    /**
     * 单事务：删除 [deleteIds]（级联 record_tags/save_ops）、清孤立 tags；
     * 对 [purgeIds] 置 local_uri=NULL、local_uri_purged_at=now、export_state='failed'、save_state='pending'；
     * 按 (target,uri) 去重插入 [inserts]（已存在的 URI 保留原行）。
     */
    suspend fun applyDeletions(deleteIds: Set<Long>, purgeIds: Set<Long>, inserts: List<PendingInsert>, now: Long)

    suspend fun pendingByTarget(target: String): List<PendingDeletionEntity>
    suspend fun deletePending(id: Long)
    suspend fun logCleanup(run: CleanupRunEntity)
    suspend fun trimCleanupRuns(keep: Int)
    suspend fun recordIdBySourceUri(uri: String): Long?
    suspend fun clearSourceUri(recordId: Long, now: Long)
}
```

`.../domain/cleanup/CleanupResult.kt`：

```kotlin
package com.mixva.app.domain.cleanup

data class CleanupResult(
    val deletedRecords: Int,
    val freedBytes: Long,
    val emitterDeletedCount: Int,
    val result: String
)
```

- [ ] **Step 2: 写失败测试**

`CleanupUseCaseTest.kt`：

```kotlin
package com.mixva.app.domain.cleanup

import com.mixva.app.data.db.entity.CleanupRunEntity
import com.mixva.app.data.db.entity.PendingDeletionEntity
import com.mixva.app.data.db.entity.RecordEntity
import com.mixva.app.data.repo.FakeFileStore
import com.mixva.app.domain.emitter.EmitterFile
import com.mixva.app.domain.emitter.EmitterRepository
import com.mixva.app.domain.emitter.EmitterStats
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CleanupUseCaseTest {
    private class FakeStore : CleanupStore {
        var saved = mutableListOf<RecordEntity>()
        var unsaved = mutableListOf<RecordEntity>()
        var drafts = mutableListOf<RecordEntity>()
        var privatePending = mutableListOf<PendingDeletionEntity>()
        val deletedRecords = mutableSetOf<Long>()
        val purged = mutableSetOf<Long>()
        val pending = mutableListOf<PendingDeletionEntity>()
        var audit: CleanupRunEntity? = null
        var sourceMap = mutableMapOf<String, Long>()
        var cleared = mutableSetOf<Long>()
        override suspend fun savedOlderThan(cutoff: Long) = saved
        override suspend fun exportedUnsavedOlderThan(cutoff: Long) = unsaved
        override suspend fun draftsOlderThan(cutoff: Long) = drafts
        override suspend fun pendingPrivateFor(recordIds: Set<Long>) = privatePending.filter { it.recordId in recordIds }
        override suspend fun orphanPrivatePending() = privatePending.filter { it.recordId == null }
        override suspend fun deleteRecords(ids: Set<Long>) { deletedRecords += ids }
        override suspend fun applyDeletions(deleteIds: Set<Long>, purgeIds: Set<Long>, inserts: List<PendingInsert>, now: Long) {
            deletedRecords += deleteIds
            purged += purgeIds
            inserts.forEach { ins ->
                if (pending.none { it.target == ins.target && it.uri == ins.uri }) {
                    pending += PendingDeletionEntity(recordId = ins.recordId, target = ins.target, uri = ins.uri, createdAt = now)
                }
            }
        }
        override suspend fun trimCleanupRuns(keep: Int) {}
        override suspend fun pendingByTarget(target: String) = (privatePending + pending).filter { it.target == target }
        override suspend fun deletePending(id: Long) {
            pending.removeAll { it.id == id }
            privatePending.removeAll { it.id == id }
        }
        override suspend fun logCleanup(run: CleanupRunEntity) { audit = run }
        override suspend fun recordIdBySourceUri(uri: String) = sourceMap[uri]
        override suspend fun clearSourceUri(recordId: Long, now: Long) { cleared += recordId }
    }

    private class FakeEmitter(var ok: Boolean = true) : EmitterRepository {
        val deleted = mutableListOf<String>()
        override suspend fun list(treeUri: String) = listOf(EmitterFile("a.wav", "e/a", 10))
        override suspend fun delete(uri: String): Boolean { deleted += uri; return ok }
        override suspend fun stats(treeUri: String) = EmitterStats(1, 10)
    }

    private fun rec(id: Long, local: String? = null) = RecordEntity(
        id = id, fileName = "f$id.mp4", videoUri = "v$id", durationMs = 1000,
        offsetMs = 0, localUri = local, createdAt = 1
    )

    private fun use(store: FakeStore, emitter: FakeEmitter, files: FakeFileStore) =
        CleanupUseCase(store, emitter, files)

    @Test fun `saved old records deleted and private files removed`() = runTest {
        val s = FakeStore().apply {
            saved += rec(1, "/p/1.mp4")
            privatePending += PendingDeletionEntity(id = 9, recordId = 1, target = "private", uri = "/p/stale", createdAt = 1)
        }
        val files = FakeFileStore()
        val r = use(s, FakeEmitter(), files).run(10, 100L, emptySet())
        assertEquals(setOf(1L), s.deletedRecords)
        assertTrue(files.deleted.contains("/p/stale"))
        assertEquals("ok", r.result)
        assertNotNull(s.audit)
    }

    @Test fun `exported unsaved is purged not deleted`() = runTest {
        val s = FakeStore().apply { unsaved += rec(2, "/p/2.mp4") }
        val files = FakeFileStore()
        use(s, FakeEmitter(), files).run(10, 100L, emptySet())
        assertEquals(setOf(2L), s.purged)
        assertTrue(s.deletedRecords.isEmpty())
        assertTrue(files.deleted.contains("/p/2.mp4"))
    }

    @Test fun `old draft is deleted`() = runTest {
        val s = FakeStore().apply { drafts += rec(3, "/p/3.mp4") }
        use(s, FakeEmitter(), FakeFileStore()).run(10, 100L, emptySet())
        assertEquals(setOf(3L), s.deletedRecords)
    }

    @Test fun `selected emitter wav deleted and marked`() = runTest {
        val s = FakeStore().apply { sourceMap["e/a"] = 7L }
        val e = FakeEmitter()
        val r = use(s, e, FakeFileStore()).run(10, 100L, setOf("e/a"))
        assertEquals(listOf("e/a"), e.deleted)
        assertEquals(setOf(7L), s.cleared)
        assertEquals(1, r.emitterDeletedCount)
    }

    @Test fun `file delete failure yields partial and keeps pending`() = runTest {
        val s = FakeStore().apply { unsaved += rec(4, "/p/4.mp4") }
        val files = FakeFileStore().apply { failDelete = true }
        val r = use(s, FakeEmitter(), files).run(10, 100L, emptySet())
        assertEquals("partial", r.result)
        assertTrue(s.pending.any { it.uri == "/p/4.mp4" })
    }

    @Test fun `emitter delete failure enqueues`() = runTest {
        val s = FakeStore()
        val r = use(s, FakeEmitter(ok = false), FakeFileStore()).run(10, 100L, setOf("e/a"))
        assertEquals("partial", r.result)
        assertTrue(s.pending.any { it.target == "emitter" && it.uri == "e/a" })
    }
}
```

- [ ] **Step 3: 运行确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.cleanup.CleanupUseCaseTest"`
Expected: FAIL（类未定义）。

- [ ] **Step 4: 实现清理编排**

`.../domain/cleanup/CleanupUseCase.kt`：

```kotlin
package com.mixva.app.domain.cleanup

import com.mixva.app.data.db.entity.CleanupRunEntity
import com.mixva.app.data.repo.FileStore
import com.mixva.app.domain.emitter.EmitterRepository

class CleanupUseCase(
    private val store: CleanupStore,
    private val emitter: EmitterRepository,
    private val files: FileStore
) {
    suspend fun run(cutoffDays: Int, now: Long, selectedEmitterUris: Set<String>): CleanupResult {
        val cutoff = now - cutoffDays * 86_400_000L
        val saved = store.savedOlderThan(cutoff)
        val unsaved = store.exportedUnsavedOlderThan(cutoff)
        val drafts = store.draftsOlderThan(cutoff)
        val savedIds = saved.map { it.id }.toSet()

        val captured = mutableSetOf<String>()
        store.pendingPrivateFor(savedIds).forEach { captured += it.uri }
        store.orphanPrivatePending().forEach { captured += it.uri }
        (saved + unsaved + drafts).forEach { it.localUri?.let { u -> captured += u } }

        val existingUris = (store.pendingPrivateFor(savedIds) + store.orphanPrivatePending()).map { it.uri }.toSet()
        val inserts = captured.filter { it !in existingUris }.map { PendingInsert(null, "private", it) }

        store.applyDeletions(savedIds + drafts.map { it.id }.toSet(), unsaved.map { it.id }.toSet(), inserts, now)

        var partial = false
        var freed = 0L
        store.pendingByTarget("private").forEach { p ->
            val size = java.io.File(p.uri).length()
            if (files.delete(p.uri)) {
                freed += size
                store.deletePending(p.id)
            } else partial = true
        }

        var emitterDeleted = 0
        selectedEmitterUris.forEach { uri ->
            if (emitter.delete(uri)) {
                emitterDeleted++
                store.recordIdBySourceUri(uri)?.let { store.clearSourceUri(it, now) }
            } else {
                store.applyDeletions(emptySet(), emptySet(), listOf(PendingInsert(null, "emitter", uri)), now)
                partial = true
            }
        }

        val result = if (partial) "partial" else "ok"
        store.logCleanup(
            CleanupRunEntity(
                cutoffDays = cutoffDays,
                deletedRecords = savedIds.size + drafts.size,
                freedBytes = freed,
                emitterDeletedCount = emitterDeleted,
                result = result,
                startedAt = now,
                finishedAt = now
            )
        )
        store.trimCleanupRuns(50)
        return CleanupResult(savedIds.size + drafts.size, freed, emitterDeleted, result)
    }
}
```

- [ ] **Step 5: 运行通过并提交**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.cleanup.*"`
Expected: PASS（6 个用例）。

```bash
git add android
git commit -m "feat(m3): add cleanup orchestration and emitter port"
```

## Chunk 4b: M3 发射器 SAF 实现 + 删除重试（S）

### Task 17: SAF 发射器实现 + 删除重试消费（S）

**Files:**
- Create: `.../storage/SafEmitterRepository.kt`
- Create: `.../domain/emitter/EmitterRetryUseCase.kt`
- Test: `android/app/src/test/java/com/mixva/app/domain/emitter/EmitterRetryUseCaseTest.kt`

- [ ] **Step 1: 写失败测试（重试消费）**

`EmitterRetryUseCaseTest.kt`：

```kotlin
package com.mixva.app.domain.emitter

import com.mixva.app.data.db.entity.PendingDeletionEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class EmitterRetryUseCaseTest {
    private class FakeStore : EmitterPendingStore {
        val rows = mutableListOf(
            PendingDeletionEntity(id = 1, recordId = null, target = "emitter", uri = "e/ok", createdAt = 1),
            PendingDeletionEntity(id = 2, recordId = null, target = "emitter", uri = "e/bad", createdAt = 1)
        )
        val bumped = mutableSetOf<Long>()
        override suspend fun pendingEmitter() = rows
        override suspend fun deletePending(id: Long) { rows.removeAll { it.id == id } }
        override suspend fun bumpAttempt(id: Long, error: String?) { bumped += id }
    }

    private class FakeEmitter : EmitterRepository {
        override suspend fun list(treeUri: String) = emptyList<EmitterFile>()
        override suspend fun delete(uri: String) = uri == "e/ok"
        override suspend fun stats(treeUri: String) = EmitterStats(0, 0)
    }

    @Test fun `deletes reachable and bumps failures`() = runTest {
        val store = FakeStore()
        val n = EmitterRetryUseCase(store, FakeEmitter()).consume()
        assertEquals(1, n)
        assertEquals(listOf(2L), store.rows.map { it.id })
        assertEquals(setOf(2L), store.bumped)
    }
}
```

- [ ] **Step 2: 运行确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.emitter.EmitterRetryUseCaseTest"`
Expected: FAIL（类未定义）。

- [ ] **Step 3: 实现重试消费与 SAF 仓储**

`.../domain/emitter/EmitterRetryUseCase.kt`：

```kotlin
package com.mixva.app.domain.emitter

import com.mixva.app.data.db.entity.PendingDeletionEntity

interface EmitterPendingStore {
    suspend fun pendingEmitter(): List<PendingDeletionEntity>
    suspend fun deletePending(id: Long)
    suspend fun bumpAttempt(id: Long, error: String?)
}

class EmitterRetryUseCase(
    private val store: EmitterPendingStore,
    private val emitter: EmitterRepository
) {
    /** 连接发射器时调用；返回成功补删条数。 */
    suspend fun consume(): Int {
        var ok = 0
        store.pendingEmitter().forEach { p ->
            if (emitter.delete(p.uri)) { store.deletePending(p.id); ok++ }
            else store.bumpAttempt(p.id, "delete failed")
        }
        return ok
    }
}
```

`.../storage/SafEmitterRepository.kt`：

```kotlin
package com.mixva.app.storage

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.mixva.app.domain.emitter.EmitterFile
import com.mixva.app.domain.emitter.EmitterRepository
import com.mixva.app.domain.emitter.EmitterStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SafEmitterRepository(private val context: Context) : EmitterRepository {
    override suspend fun list(treeUri: String): List<EmitterFile>? = withContext(Dispatchers.IO) {
        runCatching {
            val root = DocumentFile.fromTreeUri(context, Uri.parse(treeUri)) ?: return@runCatching null
            if (!root.isDirectory || !root.canRead()) return@runCatching null
            val out = mutableListOf<EmitterFile>()
            collect(root, out)
            out
        }.getOrNull()
    }

    override suspend fun delete(uri: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            DocumentFile.fromSingleUri(context, Uri.parse(uri))?.delete() == true
        }.getOrDefault(false)
    }

    override suspend fun stats(treeUri: String): EmitterStats? =
        list(treeUri)?.let { EmitterStats(it.size, it.sumOf { f -> f.sizeBytes }) }

    private fun collect(dir: DocumentFile, out: MutableList<EmitterFile>) {
        dir.listFiles().forEach { f ->
            if (f.isDirectory) collect(f, out)
            else out += EmitterFile(f.name ?: "", f.uri.toString(), f.length())
        }
    }
}
```

> 卷可用空间用 `StorageStatsManager` 尽力获取，取不到仅显示已用（`stats` 已满足降级需求）。连接判定「可读且能列目录」由 `list != null` 表达；冷启动/进清理页/ON_RESUME 各检测一次，接入在 Chunk 4c 装配。

- [ ] **Step 4: 运行通过并提交**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.domain.emitter.*"`
Expected: PASS（1 个用例）。

```bash
git add android
git commit -m "feat(m3): add saf emitter repository and delete retry consumer"
```

## Chunk 4c: M3 CleanupStore 实现 + CleanupWorker（验证 I/P）

**Files（Modify/Create）：**
- Modify: `.../data/db/RecordDao.kt`、`.../data/db/PendingDeletionDao.kt`、`.../data/db/MixVaDatabase.kt`
- Create: `.../data/db/CleanupRunDao.kt`
- Create: `.../data/repo/CleanupStoreImpl.kt`
- Create: `.../worker/CleanupWorker.kt`
- Test: `android/app/src/test/java/com/mixva/app/data/repo/CleanupStoreImplTest.kt`

### Task 18: DAO 扩展 + CleanupStoreImpl + CleanupWorker

- [ ] **Step 1: 扩展 DAO 与数据库**

`RecordDao` 追加：

```kotlin
    @Query("SELECT * FROM records WHERE created_at < :cutoff AND save_state='saved'") suspend fun savedOlderThan(cutoff: Long): List<RecordEntity>
    @Query("SELECT * FROM records WHERE created_at < :cutoff AND export_state='exported' AND save_state NOT IN ('saved','saving') AND local_uri IS NOT NULL") suspend fun exportedUnsavedOlderThan(cutoff: Long): List<RecordEntity>
    @Query("SELECT * FROM records WHERE created_at < :cutoff AND export_state='failed' AND save_state='pending' AND local_uri_purged_at IS NULL") suspend fun draftsOlderThan(cutoff: Long): List<RecordEntity>
    @Query("SELECT * FROM records WHERE source_uri=:uri LIMIT 1") suspend fun bySourceUri(uri: String): RecordEntity?
    @Query("UPDATE records SET local_uri=NULL, local_uri_purged_at=:ts, export_state='failed', save_state='pending' WHERE id=:id") suspend fun purgeForCleanup(id: Long, ts: Long)
    @Query("UPDATE records SET emitter_deleted_at=:ts, source_uri=NULL WHERE id=:id") suspend fun clearSourceUri(id: Long, ts: Long)
    @Query("DELETE FROM records WHERE id IN (:ids)") suspend fun deleteByIds(ids: List<Long>)
    @Query("UPDATE records SET export_progress=:p WHERE id=:id") suspend fun setExportProgress(id: Long, p: Int)
    @Query("UPDATE records SET local_uri=:path, export_state='exported', export_progress=100 WHERE id=:id") suspend fun markExported(id: Long, path: String)
    @Query("UPDATE records SET export_attempts=export_attempts+1 WHERE id=:id") suspend fun incExportAttempts(id: Long)
```

`PendingDeletionDao` 追加：

```kotlin
    @Query("SELECT * FROM pending_deletions WHERE target='private' AND record_id IN (:ids)") suspend fun privateFor(ids: List<Long>): List<PendingDeletionEntity>
    @Query("SELECT * FROM pending_deletions WHERE target='private' AND record_id IS NULL") suspend fun orphanPrivate(): List<PendingDeletionEntity>
    @Query("SELECT * FROM pending_deletions WHERE target=:t AND uri=:uri LIMIT 1") suspend fun byTargetUri(t: String, uri: String): PendingDeletionEntity?
```

`CleanupRunDao.kt`：

```kotlin
package com.mixva.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.mixva.app.data.db.entity.CleanupRunEntity

@Dao
interface CleanupRunDao {
    @Insert suspend fun insert(r: CleanupRunEntity): Long
    @Query("SELECT COUNT(*) FROM cleanup_runs") suspend fun count(): Int
    @Query("DELETE FROM cleanup_runs WHERE id NOT IN (SELECT id FROM cleanup_runs ORDER BY id DESC LIMIT :keep)") suspend fun trim(keep: Int)
}
```

`MixVaDatabase` 增加 `abstract fun cleanupRunDao(): CleanupRunDao`。

> `withTransaction` 需 `androidx.room:room-ktx`，在 `app/build.gradle.kts` 补 `implementation("androidx.room:room-ktx:2.6.1")`。

- [ ] **Step 2: 写失败测试**

`CleanupStoreImplTest.kt`：

```kotlin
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

@RunWith(RobolectricTestRunner::class)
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
```

> `cleanup_runs` 裁剪由 `CleanupUseCase` 调用 `trimCleanupRuns(50)` 落地。

- [ ] **Step 3: 实现 CleanupStoreImpl**

`.../data/repo/CleanupStoreImpl.kt`：

```kotlin
package com.mixva.app.data.repo

import androidx.room.withTransaction
import com.mixva.app.data.db.MixVaDatabase
import com.mixva.app.data.db.entity.CleanupRunEntity
import com.mixva.app.data.db.entity.PendingDeletionEntity
import com.mixva.app.data.db.entity.RecordEntity
import com.mixva.app.domain.cleanup.CleanupStore
import com.mixva.app.domain.cleanup.PendingInsert

class CleanupStoreImpl(private val db: MixVaDatabase) : CleanupStore {
    private val records = db.recordDao()
    private val tags = db.tagDao()
    private val pending = db.pendingDeletionDao()
    private val runs = db.cleanupRunDao()

    override suspend fun savedOlderThan(cutoff: Long) = records.savedOlderThan(cutoff)
    override suspend fun exportedUnsavedOlderThan(cutoff: Long) = records.exportedUnsavedOlderThan(cutoff)
    override suspend fun draftsOlderThan(cutoff: Long) = records.draftsOlderThan(cutoff)
    override suspend fun pendingPrivateFor(recordIds: Set<Long>) =
        if (recordIds.isEmpty()) emptyList() else pending.privateFor(recordIds.toList())
    override suspend fun orphanPrivatePending() = pending.orphanPrivate()

    override suspend fun applyDeletions(deleteIds: Set<Long>, purgeIds: Set<Long>, inserts: List<PendingInsert>, now: Long) {
        db.withTransaction {
            if (deleteIds.isNotEmpty()) records.deleteByIds(deleteIds.toList())
            tags.deleteOrphans()
            purgeIds.forEach { records.purgeForCleanup(it, now) }
            inserts.forEach { p ->
                if (pending.byTargetUri(p.target, p.uri) == null) {
                    pending.insert(PendingDeletionEntity(recordId = p.recordId, target = p.target, uri = p.uri, createdAt = now))
                }
            }
        }
    }

    override suspend fun pendingByTarget(target: String) = pending.byTarget(target)
    override suspend fun deletePending(id: Long) = pending.delete(id)
    override suspend fun logCleanup(run: CleanupRunEntity) { runs.insert(run) }
    override suspend fun trimCleanupRuns(keep: Int) = runs.trim(keep)
    override suspend fun recordIdBySourceUri(uri: String) = records.bySourceUri(uri)?.id
    override suspend fun clearSourceUri(recordId: Long, now: Long) = records.clearSourceUri(recordId, now)
}
```

- [ ] **Step 4: 实现 CleanupWorker**

`.../worker/CleanupWorker.kt`：

```kotlin
package com.mixva.app.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.mixva.app.MixVaApp

class CleanupWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as MixVaApp).container
        val days = inputData.getInt(KEY_DAYS, 10)
        val uris = inputData.getStringArray(KEY_URIS)?.toSet() ?: emptySet()
        return runCatching {
            c.cleanupUseCase.run(days, System.currentTimeMillis(), uris)
            Result.success()
        }.getOrElse { Result.failure() }
    }

    companion object {
        const val KEY_DAYS = "days"
        const val KEY_URIS = "uris"
        const val UNIQUE_NAME = "cleanup/run"
    }
}
```

- [ ] **Step 5: 运行通过并提交**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.mixva.app.data.repo.CleanupStoreImplTest"`
Expected: PASS。

```bash
git add android
git commit -m "feat(m3): add cleanup store impl and worker"
```

## Chunk 4d: M3 装配（相册/文件/路径/容器/Worker/Manifest）

**产出：** MediaStore 相册实现、文件删除实现、SAF→缓存路径解析、`AppContainer` 装配、`ExportWorker`/`SaveWorker`、前台服务与通知、`MixVaApp` 注入容器。完成后可 `assembleDebug` 并做真机回归（I/J/L/M/Q/S）。

### Task 19: 真实实现与装配

**Files（Create/Modify）：**
- Create: `.../storage/MediaStoreAlbumRepository.kt`
- Create: `.../storage/FileStoreImpl.kt`
- Create: `.../storage/PathResolver.kt`
- Create: `.../data/repo/EmitterPendingStoreImpl.kt`
- Create: `.../AppContainer.kt`
- Create: `.../worker/ExportWorker.kt`
- Create: `.../worker/SaveWorker.kt`
- Create: `.../worker/Notifications.kt`
- Modify: `.../MixVaApp.kt`
- Modify: `android/app/src/main/AndroidManifest.xml`
- Test: 无（真机验证见 Step 4）

- [ ] **Step 1: 相册、文件、路径实现**

`.../storage/MediaStoreAlbumRepository.kt`：

```kotlin
package com.mixva.app.storage

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import com.mixva.app.data.repo.AlbumEntry
import com.mixva.app.data.repo.AlbumRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

class MediaStoreAlbumRepository(private val resolver: ContentResolver) : AlbumRepository {
    private val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    override suspend fun findCompleted(displayName: String, relativePath: String): AlbumEntry? = withContext(Dispatchers.IO) {
        resolver.query(
            collection, arrayOf(MediaStore.Video.Media._ID),
            "${MediaStore.Video.Media.DISPLAY_NAME}=? AND ${MediaStore.Video.Media.RELATIVE_PATH}=?",
            arrayOf(displayName, "$relativePath/"), null
        )?.use { c ->
            if (c.moveToFirst()) AlbumEntry(ContentUris.withAppendedId(collection, c.getLong(0)).toString(), displayName) else null
        }
    }

    override suspend fun purgeStalePending(displayName: String, relativePath: String, now: Long) = withContext(Dispatchers.IO) {
        resolver.delete(
            collection,
            "${MediaStore.Video.Media.DISPLAY_NAME}=? AND ${MediaStore.Video.Media.RELATIVE_PATH}=? AND ${MediaStore.Video.Media.IS_PENDING}=1",
            arrayOf(displayName, "$relativePath/")
        )
        Unit
    }

    override suspend fun insert(displayName: String, relativePath: String, localPath: String): AlbumEntry = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.RELATIVE_PATH, "$relativePath/")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("insert failed")
        try {
            resolver.openOutputStream(uri)!!.use { out -> File(localPath).inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        AlbumEntry(uri.toString(), displayName)
    }

    override suspend fun delete(uri: String) = withContext(Dispatchers.IO) {
        resolver.delete(Uri.parse(uri), null, null)
    }
}
```

`.../storage/FileStoreImpl.kt`：

```kotlin
package com.mixva.app.storage

import android.content.Context
import android.net.Uri
import com.mixva.app.data.repo.FileStore
import java.io.File

class FileStoreImpl(private val context: Context) : FileStore {
    override fun delete(path: String): Boolean = runCatching {
        if (path.startsWith("content:")) context.contentResolver.delete(Uri.parse(path), null, null) > 0
        else File(path).delete()
    }.getOrDefault(false)
}
```

`.../storage/PathResolver.kt`：

```kotlin
package com.mixva.app.storage

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

interface PathResolver {
    suspend fun videoPath(uri: String): String?
    suspend fun cacheMicPath(uri: String?): String?
}

class SafPathResolver(private val context: Context, private val cacheDir: File) : PathResolver {
    override suspend fun videoPath(uri: String): String? = copyToCache(uri, "video")
    override suspend fun cacheMicPath(uri: String?): String? = uri?.let { copyToCache(it, "mic") }

    private suspend fun copyToCache(uri: String, prefix: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val out = File(cacheDir, "${prefix}_${System.nanoTime()}")
            context.contentResolver.openInputStream(Uri.parse(uri))?.use { input ->
                out.outputStream().use { input.copyTo(it) }
            } ?: return@runCatching null
            out.absolutePath
        }.getOrNull()
    }
}
```

`.../data/repo/EmitterPendingStoreImpl.kt`：

```kotlin
package com.mixva.app.data.repo

import com.mixva.app.data.db.MixVaDatabase
import com.mixva.app.domain.emitter.EmitterPendingStore

class EmitterPendingStoreImpl(private val db: MixVaDatabase) : EmitterPendingStore {
    private val dao = db.pendingDeletionDao()
    override suspend fun pendingEmitter() = dao.byTarget("emitter")
    override suspend fun deletePending(id: Long) = dao.delete(id)
    override suspend fun bumpAttempt(id: Long, error: String?) = dao.bump(id, error)
}
```

- [ ] **Step 2: AppContainer 与 MixVaApp**

`.../AppContainer.kt`：

```kotlin
package com.mixva.app

import android.content.Context
import androidx.room.Room
import com.mixva.app.data.db.MixVaDatabase
import com.mixva.app.data.repo.*
import com.mixva.app.domain.align.AlignCoordinator
import com.mixva.app.domain.align.AlignUseCase
import com.mixva.app.domain.cleanup.CleanupUseCase
import com.mixva.app.domain.emitter.EmitterRetryUseCase
import com.mixva.app.domain.export.ExportUseCase
import com.mixva.app.domain.preview.PreviewUseCase
import com.mixva.app.domain.usecase.RecoverStaleWorkUseCase
import com.mixva.app.domain.usecase.SaveToAlbumUseCase
import com.mixva.app.media.FfmpegMediaEngine
import com.mixva.app.media.RawPcmExtractor
import com.mixva.app.storage.*
import java.io.File

class AppContainer(context: Context) {
    private val cacheDir = File(context.cacheDir, "mixva").apply { mkdirs() }
    val db: MixVaDatabase = Room.databaseBuilder(context, MixVaDatabase::class.java, "mixva.db")
        .addCallback(MixVaDatabase.CHECK_CALLBACK)
        .setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
        .build()

    val recordRepository = RecordRepository(db.recordDao(), db.saveOpDao(), db.pendingDeletionDao())
    val fileStore: FileStore = FileStoreImpl(context)
    val media = FfmpegMediaEngine(context)
    val pcm = RawPcmExtractor(media, cacheDir)
    val alignCoordinator = AlignCoordinator(pcm, AlignUseCase())
    val previewUseCase = PreviewUseCase(media, cacheDir)
    val exportUseCase = ExportUseCase(media, File(cacheDir, "export").apply { mkdirs() }.absolutePath)
    val albumRepository: AlbumRepository = MediaStoreAlbumRepository(context.contentResolver)
    val saveToAlbumUseCase = SaveToAlbumUseCase(recordRepository, albumRepository, fileStore, "Movies/MixVA")
    val emitterRepository = SafEmitterRepository(context)
    val cleanupStore = CleanupStoreImpl(db)
    val cleanupUseCase = CleanupUseCase(cleanupStore, emitterRepository, fileStore)
    val emitterRetry = EmitterRetryUseCase(EmitterPendingStoreImpl(db), emitterRepository)
    val pathResolver: PathResolver = SafPathResolver(context, cacheDir)
    val recoverStale = RecoverStaleWorkUseCase(recordRepository, fileStore)
}
```

`.../MixVaApp.kt`：

```kotlin
package com.mixva.app

import android.app.Application

class MixVaApp : Application() {
    lateinit var container: AppContainer
        private set
    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
```

- [ ] **Step 3: Worker、通知与 Manifest**

`.../worker/Notifications.kt`：

```kotlin
package com.mixva.app.worker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat

object Notifications {
    const val CHANNEL = "export"
    fun ensureChannel(context: Context) {
        val mgr = context.getSystemService(NotificationManager::class.java)
        mgr.createNotificationChannel(NotificationChannel(CHANNEL, "导出", NotificationManager.IMPORTANCE_LOW))
    }
    fun export(context: Context): Notification =
        NotificationCompat.Builder(context, CHANNEL)
            .setContentTitle("正在导出")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .build()
}
```

`.../worker/ExportWorker.kt`：

```kotlin
package com.mixva.app.worker

import android.content.Context
import androidx.work.*
import com.mixva.app.MixVaApp
import com.mixva.app.domain.export.ExportInput
import com.mixva.app.domain.export.ExportOutcome

class ExportWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getLong(KEY_RECORD_ID, -1L)
        val c = (applicationContext as MixVaApp).container
        val record = c.recordRepository.recordById(id) ?: return Result.failure()
        c.recordRepository.setExportState(id, "exporting")
        c.recordRepository.incrementExportAttempts(id)
        val attempt = record.exportAttempts + 1
        val video = c.pathResolver.videoPath(record.videoUri) ?: return fail(id)
        val mic = c.pathResolver.cacheMicPath(record.sourceUri) ?: return fail(id)
        val input = ExportInput(
            recordId = id, videoPath = video, micPath = mic,
            offsetMs = record.offsetMs.toInt(), durationMs = record.durationMs,
            videoBaseName = record.fileName.removeSuffix(".mp4").substringBeforeLast("_mic_")
        )
        val outcome = c.exportUseCase.export(input) { p ->
            c.recordRepository.setExportProgress(id, p)
            setProgress(workDataOf(KEY_PROGRESS to p))
        }
        return when (outcome) {
            is ExportOutcome.Exported -> {
                c.recordRepository.markExported(id, outcome.path)
                Result.success()
            }
            is ExportOutcome.Failed -> if (outcome.retryable && attempt < 3) {
                c.recordRepository.setExportState(id, "queued"); Result.retry()
            } else {
                c.recordRepository.setExportState(id, "failed"); Result.failure()
            }
        }
    }

    private suspend fun fail(id: Long): Result {
        (applicationContext as MixVaApp).container.recordRepository.setExportState(id, "failed")
        return Result.failure()
    }

    companion object {
        const val KEY_RECORD_ID = "record_id"
        const val KEY_PROGRESS = "progress"
        fun uniqueName(recordId: Long) = "records/$recordId/export"
        fun request(id: Long) = OneTimeWorkRequestBuilder<ExportWorker>()
            .setInputData(workDataOf(KEY_RECORD_ID to id))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }
}
```

`.../worker/SaveWorker.kt`：

```kotlin
package com.mixva.app.worker

import android.content.Context
import androidx.work.*
import com.mixva.app.MixVaApp
import com.mixva.app.domain.usecase.SaveResult

class SaveWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getLong(ExportWorker.KEY_RECORD_ID, -1L)
        val c = (applicationContext as MixVaApp).container
        val record = c.recordRepository.recordById(id) ?: return Result.failure()
        val local = record.localUri ?: return Result.failure()
        return when (c.saveToAlbumUseCase.save(id, local, System.currentTimeMillis())) {
            is SaveResult.Failed -> Result.retry()
            else -> Result.success()
        }
    }

    companion object {
        fun uniqueName(fileName: String) = "save/$fileName"
    }
}
```

`AndroidManifest.xml` 增加：

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
<application android:name=".MixVaApp" ...>
```

- [ ] **Step 4: 编译与真机回归**

Run: `cd android && ./gradlew :app:assembleDebug`
Expected: BUILD SUCCESSFUL。

真机回归（小米 15 + DJI Mic Mini 2S OTG）：
1. I：造 5/10 天前 saved/未完成记录，执行清理两次；saved 记录删除、相册成片保留、未完成保留、第二次不误删。
2. J/S：连发射器看文件数/已用；勾选删除成功；失败项入队，重连后 `EmitterRetryUseCase.consume()` 补删。
3. L/Q：导出中杀进程冷启动可重试；可重试错误 3 次后 failed，手动重试可归零。
4. M：负偏移裁头后视频时长不被截断、尾部补静音。

- [ ] **Step 5: 提交**

```bash
git add android
git commit -m "feat(m3): wire container, album, path resolver and workers"
```

## Chunk 5: M4 Compose UI（A 纸白 + 5 步流程 + 清理页）

**产出：** 工程入口与 Compose 依赖、A 纸白主题、完整导航、首页（选择视频/记录列表/重试/清理）、对齐屏（双轨波形/三档试听/± 微调/采用解除门控）、导出设置/进度/完成页、清理页（预览/5-10 天/发射器授权与勾选/二次确认）。每个 Task 结束都能 `assembleDebug`。

### Task 20: 工程入口 + 依赖 + 主题 + 首页

**Files：**
- Modify: `android/app/build.gradle.kts`、`android/app/src/main/AndroidManifest.xml`
- Create: `.../MainActivity.kt`
- Create: `.../ui/theme/Theme.kt`
- Create: `.../ui/nav/Routes.kt`、`.../ui/nav/AppNav.kt`
- Create: `.../ui/screen/HomeScreen.kt`、`.../ui/screen/CleanupScreen.kt`（先静态，Task 23 接 VM）
- Create: `.../ui/vm/HomeViewModel.kt`
- Modify: `.../data/repo/RecordRepository.kt`

- [ ] **Step 1: Compose 依赖与入口**

`android/build.gradle.kts` 插件加 `id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false`；`app/build.gradle.kts` 应用 `id("org.jetbrains.kotlin.plugin.compose")`，并：

```kotlin
android { buildFeatures { compose = true } }
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.navigation:navigation-compose:2.8.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
}
```

`.../MainActivity.kt`：

```kotlin
package com.mixva.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.mixva.app.ui.nav.AppNav
import com.mixva.app.ui.theme.MixVaTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MixVaTheme { AppNav() } }
    }
}
```

`AndroidManifest.xml` 的 `<application>` 内加 launcher activity：

```xml
<activity android:name=".MainActivity" android:exported="true">
    <intent-filter>
        <action android:name="android.intent.action.MAIN" />
        <category android:name="android.intent.category.LAUNCHER" />
    </intent-filter>
</activity>
```

- [ ] **Step 2: 主题与路由**

`.../ui/theme/Theme.kt`：

```kotlin
package com.mixva.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Paper = lightColorScheme(
    primary = Color(0xFF1F1F1F), onPrimary = Color.White,
    background = Color(0xFFF7F5F0), onBackground = Color(0xFF1F1F1F),
    surface = Color.White, onSurface = Color(0xFF1F1F1F),
    surfaceVariant = Color(0xFFEDEAE3), outline = Color(0xFFD6D1C7)
)
private val Type = Typography(
    titleLarge = Typography().titleLarge.copy(fontSize = 22.sp),
    titleSmall = Typography().titleSmall.copy(fontSize = 14.sp),
    bodyMedium = Typography().bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp)
)
private val Shape = Shapes(
    small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(16.dp)
)

@Composable
fun MixVaTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = Paper, typography = Type, shapes = Shape, content = content)
```

`.../ui/nav/Routes.kt`：

```kotlin
package com.mixva.app.ui.nav

object Routes {
    const val HOME = "home"
    const val CLEANUP = "cleanup"
    const val ALIGN = "align?video={video}"
    fun align(videoUri: String) = "align?video=${android.net.Uri.encode(videoUri)}"
}
```

`.../ui/nav/AppNav.kt`：

```kotlin
package com.mixva.app.ui.nav

import androidx.compose.runtime.Composable
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.mixva.app.ui.screen.CleanupScreen
import com.mixva.app.ui.screen.HomeScreen

@Composable
fun AppNav() {
    val nav = rememberNavController()
    NavHost(nav, startDestination = Routes.HOME) {
        composable(Routes.HOME) {
            HomeScreen(
                onCleanup = { nav.navigate(Routes.CLEANUP) },
                onVideoPicked = { uri -> nav.navigate(Routes.align(uri)) }
            )
        }
        composable(
            Routes.ALIGN,
            arguments = listOf(navArgument("video") { type = NavType.StringType; defaultValue = "" })
        ) { entry ->
            val video = entry.arguments?.getString("video").orEmpty()
            com.mixva.app.ui.screen.AlignRoute(videoUri = video, onBack = { nav.popBackStack() })
        }
        composable(Routes.CLEANUP) { CleanupScreen(onBack = { nav.popBackStack() }) }
    }
}
```

> 导出/进度/完成路由在 Task 22 追加到本 `NavHost`。

- [ ] **Step 3: 首页（选择视频 + 记录列表）**

`RecordRepository` 追加：

```kotlin
    fun observeAll() = records.observeAll()
    suspend fun resetExportAttempts(id: Long) {
        val r = records.byId(id) ?: return
        records.update(r.copy(exportAttempts = 0))
    }
```

`.../ui/vm/HomeViewModel.kt`：

```kotlin
package com.mixva.app.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mixva.app.data.repo.RecordRepository
import kotlinx.coroutines.launch

class HomeViewModel(private val repo: RecordRepository) : ViewModel() {
    val records = repo.observeAll()
    fun retry(id: Long, enqueue: (Long) -> Unit) = viewModelScope.launch {
        repo.resetExportAttempts(id)
        repo.setExportState(id, "queued")
        enqueue(id)
    }
}
```

`.../ui/screen/HomeScreen.kt`：

```kotlin
package com.mixva.app.ui.screen

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.work.WorkManager
import com.mixva.app.MixVaApp
import com.mixva.app.data.db.entity.RecordEntity
import com.mixva.app.ui.vm.HomeViewModel
import com.mixva.app.worker.ExportWorker

@Composable
fun HomeScreen(onCleanup: () -> Unit, onVideoPicked: (String) -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as MixVaApp
    val model = viewModel { HomeViewModel(app.container.recordRepository) }
    val records by model.records.collectAsState(initial = emptyList())
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching {
            ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        onVideoPicked(uri.toString())
    }
    Scaffold(floatingActionButton = {
        FloatingActionButton(onClick = { picker.launch(arrayOf("video/*")) }) { Text("+") }
    }, topBar = {
        TopAppBar(title = { Text("MixVA") }, actions = { TextButton(onClick = onCleanup) { Text("清理") } })
    }) { pad ->
        LazyColumn(Modifier.padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(records, key = { it.id }) { r ->
                RecordRow(r, onRetry = {
                    model.retry(r.id) { id ->
                        WorkManager.getInstance(ctx).enqueueUniqueWork(
                            ExportWorker.uniqueName(id),
                            androidx.work.ExistingWorkPolicy.KEEP,
                            ExportWorker.request(id)
                        )
                    }
                })
            }
        }
    }
}

@Composable
private fun RecordRow(r: RecordEntity, onRetry: () -> Unit) {
    Card {
        Column(Modifier.padding(12.dp)) {
            Text(r.fileName, style = MaterialTheme.typography.titleSmall)
            Text("导出 ${r.exportState} ${r.exportProgress}% · 保存 ${r.saveState}")
            if (r.exportState == "failed") TextButton(onClick = onRetry) { Text("重试") }
            if (r.emitterDeletedAt != null) Text("源 WAV 已从发射器删除", style = MaterialTheme.typography.bodyMedium)
            if (r.localUri == null && r.saveState != "saved") Text("原文件已清理，可重新对齐导出")
        }
    }
}
```

- [ ] **Step 4: 清理页静态版（Task 23 接 VM）**

`.../ui/screen/CleanupScreen.kt`：

```kotlin
package com.mixva.app.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CleanupScreen(onBack: () -> Unit) {
    Scaffold(topBar = { TopAppBar(title = { Text("清理") }, navigationIcon = { TextButton(onClick = onBack) { Text("返回") } }) }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("清理功能在下一步接入")
        }
    }
}
```

- [ ] **Step 5: 编译并提交**

Run: `cd android && ./gradlew :app:assembleDebug`
Expected: BUILD SUCCESSFUL。

```bash
git add android
git commit -m "feat(m4): add compose entry, theme, nav and home"
```

### Task 21: 对齐屏（双轨波形 + 三档试听 + 门控）

**Files：**
- Create: `.../ui/screen/AlignScreen.kt`
- Create: `.../ui/vm/AlignViewModel.kt`
- Modify: `.../ui/nav/AppNav.kt`（已引用 `AlignRoute`，无需改路由）

- [ ] **Step 1: 实现对齐屏 composable**

`.../ui/screen/AlignScreen.kt`：

```kotlin
package com.mixva.app.ui.screen

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mixva.app.MixVaApp
import com.mixva.app.ui.vm.AlignViewModel

enum class PreviewTrack { ORIGINAL, MIC, MIX }

data class AlignUiState(
    val offsetMs: Int = 0,
    val confidence: Double = 0.0,
    val needsRefine: Boolean = true,
    val track: PreviewTrack = PreviewTrack.MIX,
    val refWave: List<Float> = emptyList(),
    val micWave: List<Float> = emptyList(),
    val loading: Boolean = false
)

@Composable
fun AlignRoute(videoUri: String, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as MixVaApp
    val vm = viewModel { AlignViewModel(app.container) }
    val state by vm.state.collectAsState()
    LaunchedEffect(videoUri) { vm.load(videoUri) }
    DisposableEffect(Unit) { onDispose { vm.release() } }
    AlignScreen(state, onOffset = vm::onOffset, onTrack = vm::onTrack, onAdopt = vm::onAdopt, onExport = { /* Task 22 导航 */ }, onBack = onBack)
}

@Composable
fun AlignScreen(
    state: AlignUiState,
    onOffset: (Int) -> Unit,
    onTrack: (PreviewTrack) -> Unit,
    onAdopt: () -> Unit,
    onExport: () -> Unit,
    onBack: () -> Unit
) {
    val waveColor = MaterialTheme.colorScheme.primary
    val micColor = MaterialTheme.colorScheme.outline
    Scaffold(topBar = { TopAppBar(title = { Text("波形对齐") }, navigationIcon = { TextButton(onClick = onBack) { Text("返回") } }) }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Canvas(Modifier.fillMaxWidth().height(160.dp)) {
                drawWave(state.refWave, waveColor, 0.25f)
                drawWave(state.micWave, micColor, 0.75f)
            }
            Text("偏移 ${state.offsetMs} ms · 置信度 ${"%.2f".format(state.confidence)}")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onOffset(state.offsetMs - 10) }) { Text("-10ms") }
                OutlinedButton(onClick = { onOffset(state.offsetMs + 10) }) { Text("+10ms") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PreviewTrack.entries.forEach { t ->
                    FilterChip(selected = state.track == t, onClick = { onTrack(t) }, label = { Text(t.name) })
                }
            }
            if (state.needsRefine) Text("置信度偏低，请试听或微调后点「采用当前偏移」")
            Spacer(Modifier.weight(1f))
            Button(onClick = onAdopt) { Text("采用当前偏移") }
            Button(onClick = onExport, enabled = !state.needsRefine) { Text("开始导出") }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawWave(wave: List<Float>, color: Color, centerRatio: Float) {
    val mid = size.height * centerRatio
    val amp = size.height * 0.2f
    wave.forEachIndexed { i, v ->
        val x = size.width * i / wave.size.coerceAtLeast(1)
        drawLine(color, Offset(x, mid - v * amp), Offset(x, mid + v * amp))
    }
}
```

- [ ] **Step 2: AlignViewModel**

`.../ui/vm/AlignViewModel.kt`：

```kotlin
package com.mixva.app.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mixva.app.AppContainer
import com.mixva.app.domain.align.AlignOutcome
import com.mixva.app.domain.preview.PreviewController
import com.mixva.app.ui.screen.AlignUiState
import com.mixva.app.ui.screen.PreviewTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

class AlignViewModel(private val c: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(AlignUiState())
    val state: StateFlow<AlignUiState> = _state
    private val preview = PreviewController(viewModelScope) { offset -> rebuild(offset) }
    private var videoPath: String? = null
    private var micPath: String? = null

    fun load(videoUri: String) = viewModelScope.launch {
        _state.value = _state.value.copy(loading = true)
        videoPath = c.pathResolver.videoPath(videoUri)
        _state.value = _state.value.copy(loading = false)
    }

    fun onOffset(ms: Int) {
        _state.value = _state.value.copy(offsetMs = ms, needsRefine = prevNeeds())
        preview.onOffsetChanged(ms)
    }

    private fun prevNeeds() = _state.value.needsRefine

    fun onTrack(t: PreviewTrack) { _state.value = _state.value.copy(track = t); play() }
    fun onAdopt() { _state.value = _state.value.copy(needsRefine = false) }

    private fun rebuild(offset: Int) {
        val v = videoPath ?: return
        val m = micPath ?: return
        viewModelScope.launch {
            val clips = c.previewUseCase.build(v, m, offset, 0) ?: return@launch
            val path = when (_state.value.track) {
                PreviewTrack.ORIGINAL -> clips.original
                PreviewTrack.MIC -> clips.mic
                PreviewTrack.MIX -> clips.mixed
            }
            c.player.play(path)
        }
    }

    private fun play() = rebuild(_state.value.offsetMs)

    fun release() { preview.cancel(); c.previewUseCase.clear() }
}
```

> `AppContainer` 需补 `val player = Media3PreviewPlayer(context)`（构造器持有 context）。`AlignViewModel.load` 还需在真实实现里解析视频/内录并跑 `alignCoordinator`，把 `offset/confidence/needsRefine` 填入；本步骤先打通 UI 状态与试听链路。

- [ ] **Step 3: 编译并提交**

Run: `cd android && ./gradlew :app:assembleDebug`
Expected: BUILD SUCCESSFUL。

```bash
git add android
git commit -m "feat(m4): add align screen with dual waveform and preview"
```

### Task 22: 导出设置 + 进度 + 完成页

**Files：**
- Create: `.../ui/screen/ExportScreen.kt`
- Modify: `.../ui/nav/Routes.kt`、`.../ui/nav/AppNav.kt`

- [ ] **Step 1: 路由新增**

`Routes` 加 `const val EXPORT = "export"`、`const val PROGRESS = "progress"`、`const val DONE = "done"`。`AppNav` 追加：

```kotlin
        composable(Routes.EXPORT) {
            ExportScreen(onStart = { nav.navigate(Routes.PROGRESS) }, onBack = { nav.popBackStack() })
        }
        composable(Routes.PROGRESS) {
            ProgressScreen(onDone = { nav.navigate(Routes.DONE) { popUpTo(Routes.HOME) } })
        }
        composable(Routes.DONE) {
            DoneScreen(onHome = { nav.popBackStack(Routes.HOME, inclusive = false) })
        }
```

- [ ] **Step 2: 三屏实现**

`.../ui/screen/ExportScreen.kt`：

```kotlin
package com.mixva.app.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

data class ExportUiState(
    val sourceName: String = "", val micName: String = "", val offsetMs: Int = 0,
    val fileName: String = "", val estimatedSize: String = ""
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportScreen(onStart: () -> Unit, onBack: () -> Unit, state: ExportUiState = ExportUiState()) {
    Scaffold(topBar = { TopAppBar(title = { Text("导出设置") }, navigationIcon = { TextButton(onClick = onBack) { Text("返回") } }) }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("源视频：${state.sourceName}")
            Text("内录：${state.micName}")
            Text("偏移：${state.offsetMs} ms（去对齐屏修改）")
            Text("输出：${state.fileName}")
            Text("预计大小：${state.estimatedSize} · AAC 320k")
            Spacer(Modifier.weight(1f))
            Button(onClick = onStart) { Text("开始导出") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProgressScreen(onDone: () -> Unit, progress: Int = 0) {
    Scaffold(topBar = { TopAppBar(title = { Text("导出中") }) }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
            Text("$progress%")
            Button(onClick = onDone) { Text("查看结果") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DoneScreen(onHome: () -> Unit, tags: List<String> = emptyList(), saved: Boolean = false, onSave: () -> Unit = {}) {
    Scaffold(topBar = { TopAppBar(title = { Text("完成") }) }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("标签")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                tags.forEach { AssistChip(onClick = {}, label = { Text(it) }) }
            }
            Spacer(Modifier.weight(1f))
            Button(onClick = onSave, enabled = !saved) { Text(if (saved) "已保存到相册" else "保存到相册") }
            TextButton(onClick = onHome) { Text("返回首页") }
        }
    }
}
```

- [ ] **Step 3: 编译并提交**

Run: `cd android && ./gradlew :app:assembleDebug`
Expected: BUILD SUCCESSFUL。

```bash
git add android
git commit -m "feat(m4): add export, progress and done screens"
```

### Task 23: 清理页（预览 + 授权 + 勾选 + 确认）

**Files：**
- Create: `.../domain/cleanup/CleanupPreviewUseCase.kt`
- Create: `.../storage/EmitterPrefs.kt`
- Create: `.../ui/vm/CleanupViewModel.kt`
- Modify: `.../ui/screen/CleanupScreen.kt`、`.../ui/nav/AppNav.kt`

- [ ] **Step 1: 预览用例与授权存储**

`.../domain/cleanup/CleanupPreviewUseCase.kt`：

```kotlin
package com.mixva.app.domain.cleanup

import java.io.File

data class CleanupPlan(val candidateCount: Int, val reclaimBytes: Long, val unfinishedCount: Int)

class CleanupPreviewUseCase(private val store: CleanupStore) {
    suspend fun preview(cutoffDays: Int, now: Long): CleanupPlan {
        val cutoff = now - cutoffDays * 86_400_000L
        val saved = store.savedOlderThan(cutoff)
        val unsaved = store.exportedUnsavedOlderThan(cutoff)
        val drafts = store.draftsOlderThan(cutoff)
        val bytes = (saved + unsaved + drafts).sumOf { r -> r.localUri?.let { File(it).length() } ?: 0L }
        return CleanupPlan(saved.size + drafts.size, bytes, unsaved.size)
    }
}
```

`.../storage/EmitterPrefs.kt`：

```kotlin
package com.mixva.app.storage

import android.content.Context

class EmitterPrefs(context: Context) {
    private val sp = context.getSharedPreferences("emitter", Context.MODE_PRIVATE)
    fun treeUri(): String? = sp.getString("tree", null)
    fun save(treeUri: String) { sp.edit().putString("tree", treeUri).apply() }
}
```

- [ ] **Step 2: CleanupViewModel**

`.../ui/vm/CleanupViewModel.kt`：

```kotlin
package com.mixva.app.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mixva.app.AppContainer
import com.mixva.app.domain.cleanup.CleanupPreviewUseCase
import com.mixva.app.domain.emitter.EmitterFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

data class CleanupState(
    val days: Int = 10, val candidateCount: Int = 0, val reclaimBytes: Long = 0,
    val unfinished: Int = 0, val connected: Boolean = false, val stats: String = "",
    val wavs: List<EmitterFile> = emptyList(), val selected: Set<String> = emptySet(),
    val confirm: Boolean = false
)

class CleanupViewModel(private val c: AppContainer, private val prefs: com.mixva.app.storage.EmitterPrefs) : ViewModel() {
    private val preview = CleanupPreviewUseCase(c.cleanupStore)
    private val _state = MutableStateFlow(CleanupState())
    val state: StateFlow<CleanupState> = _state

    fun refresh() = viewModelScope.launch {
        val now = System.currentTimeMillis()
        val plan = preview.preview(_state.value.days, now)
        val tree = prefs.treeUri()
        val files = tree?.let { c.emitterRepository.list(it) }
        val stats = c.emitterRepository.stats(tree ?: "")
        _state.value = _state.value.copy(
            candidateCount = plan.candidateCount, reclaimBytes = plan.reclaimBytes,
            unfinished = plan.unfinishedCount, connected = files != null,
            stats = stats?.let { "已用 ${it.usedBytes / 1024 / 1024} MB · ${it.fileCount} 个文件" } ?: "",
            wavs = files ?: emptyList()
        )
        tree?.let { c.emitterRetry.consume() }
    }

    fun setDays(d: Int) { _state.value = _state.value.copy(days = d); refresh() }
    fun toggle(uri: String) {
        val s = _state.value.selected.toMutableSet()
        if (!s.add(uri)) s.remove(uri)
        _state.value = _state.value.copy(selected = s)
    }
    fun selectSynthesized(savedUris: Set<String>) {
        _state.value = _state.value.copy(selected = _state.value.wavs.filter { it.uri in savedUris }.map { it.uri }.toSet())
    }
    fun askConfirm() { _state.value = _state.value.copy(confirm = true) }
    fun dismiss() { _state.value = _state.value.copy(confirm = false) }
    fun confirm(onDone: () -> Unit) = viewModelScope.launch {
        c.cleanupUseCase.run(_state.value.days, System.currentTimeMillis(), _state.value.selected)
        _state.value = _state.value.copy(confirm = false)
        refresh()
        onDone()
    }
}
```

- [ ] **Step 3: 清理屏接 VM**

`.../ui/screen/CleanupScreen.kt` 替换为：

```kotlin
package com.mixva.app.ui.screen

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mixva.app.MixVaApp
import com.mixva.app.storage.EmitterPrefs
import com.mixva.app.ui.vm.CleanupViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CleanupScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as MixVaApp
    val prefs = remember { EmitterPrefs(app) }
    val vm = viewModel { CleanupViewModel(app.container, prefs) }
    val s by vm.state.collectAsState()
    LaunchedEffect(Unit) { vm.refresh() }
    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        app.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        prefs.save(uri.toString()); vm.refresh()
    }
    Scaffold(topBar = { TopAppBar(title = { Text("清理") }, navigationIcon = { TextButton(onClick = onBack) { Text("返回") } }) }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = s.days == 5, onClick = { vm.setDays(5) }, label = { Text("5 天") })
                FilterChip(selected = s.days == 10, onClick = { vm.setDays(10) }, label = { Text("10 天") })
            }
            Text("将删除 ${s.candidateCount} 条记录，可回收 ${s.reclaimBytes / 1024 / 1024} MB；未完成 ${s.unfinished} 条保留")
            if (s.connected) {
                Card { Column(Modifier.padding(12.dp)) { Text("发射器"); Text(s.stats) } }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { vm.selectSynthesized(emptySet()) }) { Text("一键选已合成素材") }
                }
                LazyColumn(Modifier.heightIn(max = 220.dp)) {
                    items(s.wavs, key = { it.uri }) { w ->
                        Row { Checkbox(checked = w.uri in s.selected, onCheckedChange = { vm.toggle(w.uri) }); Text(w.name) }
                    }
                }
            } else {
                TextButton(onClick = { treePicker.launch(null) }) { Text("连接发射器") }
            }
            Spacer(Modifier.weight(1f))
            Button(onClick = { vm.askConfirm() }) { Text("执行清理") }
        }
    }
    if (s.confirm) {
        AlertDialog(
            onDismissRequest = { vm.dismiss() },
            title = { Text("确认清理") },
            text = { Text("将删除 ${s.candidateCount} 条已保存记录及私有副本，相册成片保留。") },
            confirmButton = { TextButton(onClick = { vm.confirm {} }) { Text("确认") } },
            dismissButton = { TextButton(onClick = { vm.dismiss() }) { Text("取消") } }
        )
    }
}
```

- [ ] **Step 4: 编译与手工走查**

Run: `cd android && ./gradlew :app:assembleDebug`
Expected: BUILD SUCCESSFUL。

手工走查：首页选视频→对齐（低置信可点「采用」解除门控、三档试听、± 微调）→导出→进度→完成→保存；清理页 5/10 切换与预览、连接发射器授权、勾选、二次确认。

- [ ] **Step 5: 提交**

```bash
git add android
git commit -m "feat(m4): wire cleanup screen with preview and emitter auth"
```

> 计划完成。M2 出口条件（锁定时间戳正则 + 阈值回归）待真实样本到位后回填 `TimestampParserTest` 与阈值断言；其余验收按 §9 表 A–S 在 Chunk 1–5 落地后真机执行。

