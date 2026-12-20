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

    fun resume() = player.play()

    val positionMs: Long get() = player.currentPosition

    val durationMs: Long get() = player.duration.coerceAtLeast(0)

    fun release() = player.release()
}
