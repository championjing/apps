package com.mixva.app.domain.match

import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 从文件名里找出时间戳。
 *
 * 内录设备（TX…、MIC… 等）没有统一命名规则，时间戳可能出现在文件名任意位置，
 * 也可能带有任意前缀/后缀，所以这里不锚定开头，而是在整段文件名里搜索
 * `yyyyMMdd` + `HHmm`（可选秒）的组合，并对年月日时分做有效性校验。
 */
class TimestampParser {
    private val re = Regex(
        """(?<!\d)(\d{4})(\d{2})(\d{2})[_\-. ]?(\d{2})(\d{2})(?:[_\-. ]?(\d{2}))?(?!\d)"""
    )

    fun parse(fileName: String): Long? {
        val base = fileName.substringBeforeLast('.', fileName)
        for (m in re.findAll(base)) {
            val g = m.groupValues
            val year = g[1].toInt()
            if (year !in 1990..2100) continue
            val second = g[6].ifBlank { "0" }.toInt()
            val ms = runCatching {
                LocalDateTime.of(year, g[2].toInt(), g[3].toInt(), g[4].toInt(), g[5].toInt(), second)
                    .atZone(ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()
            }.getOrNull()
            if (ms != null) return ms
        }
        return null
    }
}
