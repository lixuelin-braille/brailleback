/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 导出进度计算：百分比与刷新节流，纯 JVM 便于单测。
 */

package com.linxi.brailleback

internal object ExportProgress {

    /** 已处理字符数换算成 0..100；总长为 0 时视为已完成。 */
    fun percent(processed: Int, total: Int): Int {
        if (total <= 0) return 100
        return ((processed.toLong() * 100L) / total.toLong())
            .toInt()
            .coerceIn(0, 100)
    }

    /**
     * 是否值得投递一次进度更新：首次、到达 100%、百分比前进至少 5 个点，
     * 或距上次更新已满 1 秒。避免大书进度回调刷爆主线程消息队列。
     */
    fun shouldReport(previousPercent: Int, currentPercent: Int, elapsedMs: Long): Boolean =
        previousPercent < 0 ||
            currentPercent >= 100 ||
            currentPercent - previousPercent >= 5 ||
            elapsedMs >= 1000L
}
