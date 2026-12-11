package com.mixva.app.domain.export

sealed interface ExportOutcome {
    data class Exported(val path: String) : ExportOutcome
    data class Failed(val message: String, val retryable: Boolean) : ExportOutcome
}
