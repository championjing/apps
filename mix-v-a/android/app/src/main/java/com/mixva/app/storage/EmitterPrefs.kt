package com.mixva.app.storage

import android.content.Context

class EmitterPrefs(context: Context) {
    private val sp = context.getSharedPreferences("emitter", Context.MODE_PRIVATE)
    fun treeUri(): String? = sp.getString("tree", null)
    fun save(treeUri: String) { sp.edit().putString("tree", treeUri).apply() }
}
