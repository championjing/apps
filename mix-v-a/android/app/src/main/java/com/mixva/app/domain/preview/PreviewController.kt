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
