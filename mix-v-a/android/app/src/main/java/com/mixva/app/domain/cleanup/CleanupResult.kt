package com.mixva.app.domain.cleanup

data class CleanupResult(
    val deletedRecords: Int,
    val freedBytes: Long,
    val emitterDeletedCount: Int,
    val result: String
)
