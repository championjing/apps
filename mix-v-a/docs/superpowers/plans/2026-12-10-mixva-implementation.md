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
