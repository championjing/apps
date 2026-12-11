package com.mixva.app.domain.align

interface AlignPort {
    fun align(refSamples: ShortArray, micSamples: ShortArray, sampleRate: Int): AlignResult
}
