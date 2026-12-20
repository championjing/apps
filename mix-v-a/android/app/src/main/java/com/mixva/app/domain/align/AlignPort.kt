package com.mixva.app.domain.align

interface AlignPort {
    /**
     * @param seedOffsetMs 由文件名时间戳得到的粗偏移（内录起点相对视频起点，毫秒），可为空。
     *   有值时先只在种子附近搜索，失败再回退到全局搜索。
     * @param searchRadiusMs 种子附近搜索半径（毫秒）。
     */
    fun align(
        refSamples: ShortArray,
        micSamples: ShortArray,
        sampleRate: Int,
        seedOffsetMs: Int? = null,
        searchRadiusMs: Int = 10_000
    ): AlignResult
}
