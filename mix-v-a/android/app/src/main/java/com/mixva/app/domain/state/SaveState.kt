package com.mixva.app.domain.state

enum class SaveState(val db: String) {
    PENDING("pending"), SAVING("saving"), SAVED("saved"), FAILED("failed");
    fun next(): SaveState? = when (this) { PENDING -> SAVING; SAVING -> SAVED; FAILED -> PENDING; SAVED -> null }
    fun fail(): SaveState { require(this == SAVING); return FAILED }
    fun retry(): SaveState { require(this == FAILED); return PENDING }
    companion object { fun from(db: String) = entries.first { it.db == db } }
}
