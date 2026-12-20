package com.mixva.app.ui.nav

object Routes {
    const val HOME = "home"
    const val PREPARE = "prepare"
    const val GAIN = "gain"
    const val ALIGN = "align/{recordId}"
    const val DONE = "done/{recordId}"
    fun align(id: Long) = "align/$id"
    fun done(id: Long) = "done/$id"
}
