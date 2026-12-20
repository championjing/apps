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
import com.mixva.app.domain.gain.GainExportUseCase
import com.mixva.app.domain.match.TimestampParser
import com.mixva.app.ui.model.MixSession
import com.mixva.app.domain.preview.PreviewUseCase
import com.mixva.app.domain.usecase.RecoverStaleWorkUseCase
import com.mixva.app.domain.usecase.SaveToAlbumUseCase
import com.mixva.app.media.FfmpegMediaEngine
import com.mixva.app.media.LoudnessAnalyzer
import com.mixva.app.media.Media3PreviewPlayer
import com.mixva.app.media.RawPcmExtractor
import com.mixva.app.media.WavScanner
import com.mixva.app.storage.*
import java.io.File

class AppContainer(context: Context) {
    private val cacheDir = File(context.cacheDir, "mixva").apply { mkdirs() }
    val db: MixVaDatabase = Room.databaseBuilder(context, MixVaDatabase::class.java, "mixva.db")
        .addCallback(MixVaDatabase.CHECK_CALLBACK)
        .addMigrations(MixVaDatabase.MIGRATION_1_2)
        .setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
        .build()

    val recordRepository = RecordRepository(db.recordDao(), db.saveOpDao(), db.pendingDeletionDao())
    val tagRepository = TagRepository(db.tagDao())
    val gainRecordRepository = GainRecordRepository(db.gainRecordDao())
    val fileStore: FileStore = FileStoreImpl(context)
    val media = FfmpegMediaEngine(context)
    val pcm = RawPcmExtractor(media, cacheDir)
    val wavScanner = WavScanner(context)
    val loudnessAnalyzer = LoudnessAnalyzer()
    val alignCoordinator = AlignCoordinator(pcm, AlignUseCase())
    val previewUseCase = PreviewUseCase(media, cacheDir)
    val exportUseCase = ExportUseCase(media, File(cacheDir, "export").apply { mkdirs() }.absolutePath)
    val gainPreviewDir = File(cacheDir, "gain-preview").apply { mkdirs() }
    val albumRepository: AlbumRepository = MediaStoreAlbumRepository(context.contentResolver)
    val gainExportUseCase = GainExportUseCase(
        media, albumRepository, File(cacheDir, "gain-export").apply { mkdirs() }.absolutePath
    )
    val saveToAlbumUseCase = SaveToAlbumUseCase(recordRepository, albumRepository, fileStore, "Movies/MixVA")
    val emitterRepository = SafEmitterRepository(context)
    val cleanupStore = CleanupStoreImpl(db)
    val cleanupUseCase = CleanupUseCase(cleanupStore, emitterRepository, fileStore)
    val emitterRetry = EmitterRetryUseCase(EmitterPendingStoreImpl(db), emitterRepository)
    val pathResolver: PathResolver = SafPathResolver(context, cacheDir)
    val recoverStale = RecoverStaleWorkUseCase(recordRepository, fileStore)
    val player = Media3PreviewPlayer(context)
    val timestampParser = TimestampParser()
    val session = MixSession()
}
