package com.mixva.app.ui.nav

object Routes {
    const val HOME = "home"
    const val IMPORT = "import"
    const val MATCH = "match"
    const val CLEANUP = "cleanup"
    const val ALIGN = "align/{recordId}"
    const val EXPORT = "export/{recordId}"
    const val PROGRESS = "progress/{recordId}"
    const val DONE = "done/{recordId}"
    fun align(id: Long) = "align/$id"
    fun export(id: Long) = "export/$id"
    fun progress(id: Long) = "progress/$id"
    fun done(id: Long) = "done/$id"
}
