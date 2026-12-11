package com.mixva.app.domain.match

import java.time.LocalDateTime
import java.time.ZoneId

class TimestampParser {
    private val re = Regex(
        """^(?:[A-Za-z]{2,6}[_-])?(\d{4})(\d{2})(\d{2})[_-]?(\d{2})(\d{2})(\d{2})?(?:[_-].*)?$"""
    )

    fun parse(fileName: String): Long? {
        val base = fileName.substringBeforeLast('.', fileName)
        val m = re.matchEntire(base) ?: return null
        val g = m.groupValues
        val second = g[6].ifBlank { "0" }.toInt()
        return try {
            LocalDateTime.of(g[1].toInt(), g[2].toInt(), g[3].toInt(), g[4].toInt(), g[5].toInt(), second)
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli()
        } catch (e: Exception) {
            null
        }
    }
}
