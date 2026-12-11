package com.mixva.app.data.repo
class FakeFileStore : FileStore {
    var failDelete = false
    val deleted = mutableListOf<String>()
    override fun delete(path: String): Boolean {
        if (failDelete) return false
        deleted += path
        return true
    }
}
