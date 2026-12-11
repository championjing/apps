package com.mixva.app.domain.state

enum class ExportState(val db: String) {
    QUEUED("queued"), EXPORTING("exporting"), EXPORTED("exported"), FAILED("failed");
    fun next(): ExportState? = when (this) { QUEUED -> EXPORTING; EXPORTING -> EXPORTED; FAILED -> QUEUED; EXPORTED -> null }
    fun fail(): ExportState { require(this == EXPORTING); return FAILED }
    fun retry(): ExportState { require(this == FAILED); return QUEUED }
    companion object { fun from(db: String) = entries.first { it.db == db } }
}
