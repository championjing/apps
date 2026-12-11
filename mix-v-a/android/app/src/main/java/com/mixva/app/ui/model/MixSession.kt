package com.mixva.app.ui.model

import com.mixva.app.domain.model.WavCandidate

class MixSession {
    var videoUri: String? = null
    var videoName: String = ""
    var videoDurationMs: Long = 0
    var videoStampMs: Long? = null
    var wavs: List<WavCandidate> = emptyList()
    var chosen: WavCandidate? = null

    fun reset() {
        videoUri = null
        videoName = ""
        videoDurationMs = 0
        videoStampMs = null
        wavs = emptyList()
        chosen = null
    }
}
