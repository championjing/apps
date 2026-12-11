package com.mixva.app.domain.export

object RetryClassifier {
    private val nonRetryable = listOf(
        "Unknown encoder", "Invalid argument", "No such file or directory",
        "Decoder not found", "Unsupported codec",
        "Invalid data", "corrupt", "moov atom not found"
    )
    fun isRetryable(message: String): Boolean = nonRetryable.none { message.contains(it, ignoreCase = true) }
}
