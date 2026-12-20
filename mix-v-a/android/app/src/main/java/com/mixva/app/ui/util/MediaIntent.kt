package com.mixva.app.ui.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.mixva.app.data.db.entity.RecordEntity
import java.io.File

fun contentUriFor(ctx: Context, source: String): Uri =
    if (source.startsWith("content://")) Uri.parse(source)
    else FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", File(source))

fun openVideo(ctx: Context, source: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUriFor(ctx, source), "video/mp4")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(intent, "播放视频"))
    }
}

fun shareVideo(ctx: Context, record: RecordEntity?) {
    record ?: return
    val source = record.albumUri ?: record.localUri ?: return
    runCatching {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, contentUriFor(ctx, source))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(intent, "分享新视频"))
    }
}

fun shareVideoUri(ctx: Context, uriString: String?) {
    uriString ?: return
    runCatching {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, Uri.parse(uriString))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(intent, "分享新视频"))
    }
}
