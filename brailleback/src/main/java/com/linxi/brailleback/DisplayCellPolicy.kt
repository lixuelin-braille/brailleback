/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

/**
 * 把驱动上报的方数换算成「实际排版和翻页用多少方」。
 *
 * 为什么要有这一层：`mDisplayCells` 一个变量同时决定两件事——重排版宽
 * （`ReaderFileLoader` 里阳光/PUA 文档按它重排）和翻页步进
 * （`ReaderPageNavigator` 一次挪一屏）。两者必须永远相等，否则排版宽 40、
 * 步进 80 时按「下一行」会整行跳过 40 格，读起来就是丢字。
 *
 * 所以上限只能钳在这个值本身，不允许拆成「排版宽」「步进」两个变量。
 *
 * 两个上限含义不同，不能合并：
 * - [MAX_REPORTED_CELLS] 判的是「这个数字像不像驱动误报」，荒谬就弃用；
 * - [MAX_READING_CELLS] 判的是「单行点显器真实最宽多少方」。40/64/80 方的
 *   单行机都真实存在，读的时候要按实宽填满——按 40 方排会让 80 方机一半屏幕
 *   永远空着、翻页次数还翻倍。再宽的（多行机按整机方数上报的）才钳住。
 *
 * 导出用的是另一套上限（`PageGeometry.MAX_COLUMNS` = 40 方，印刷版式规范），
 * 两者不要混用：纸上排版要守规范，读屏要填满设备。
 *
 * 纯逻辑，可在 JVM 单测里覆盖；Activity 只负责把值喂进来并打日志。
 */
internal object DisplayCellPolicy {

    /** 驱动误报判定上限：数值本身荒谬，按未上报处理（不是排版上限）。 */
    const val MAX_REPORTED_CELLS = 4096

    /**
     * 阅读时直接采用的方数上限。
     *
     * 单行点显器实机最宽 80 方（Focus 80、Braille Edge 等），故这一档原样采用；
     * 超过它的多半是多行机把整机方数当每行上报，按 80 方读。
     */
    const val MAX_READING_CELLS = 80

    enum class Reason {
        /** 上报值在 1..[MAX_READING_CELLS]，直接采用。 */
        DEVICE,

        /** 上报值真实但超过单行最宽，钳到 [MAX_READING_CELLS]。 */
        CLAMPED,

        /** 还没上报（0 或负数），暂用兜底宽度。 */
        NOT_REPORTED,

        /** 大得离谱，判为驱动误报，回退兜底宽度。 */
        IMPLAUSIBLE,
    }

    data class Resolved(val cells: Int, val reason: Reason)

    /**
     * 实际用于排版与翻页的方数。
     *
     * @param reportedCells 驱动上报的 numTextCells（文本列数，不含状态格）
     * @param fallback 未上报/误报时的兜底宽度（调用方的 DEFAULT_CELLS）
     */
    fun resolve(reportedCells: Int, fallback: Int): Resolved = when {
        reportedCells <= 0 -> Resolved(fallback, Reason.NOT_REPORTED)
        reportedCells > MAX_REPORTED_CELLS -> Resolved(fallback, Reason.IMPLAUSIBLE)
        reportedCells > MAX_READING_CELLS ->
            Resolved(MAX_READING_CELLS, Reason.CLAMPED)
        else -> Resolved(reportedCells, Reason.DEVICE)
    }

    /**
     * 可交给导出「跟随设备方数」的值。
     *
     * 只放行真正上报过的有效值：兜底出来的 [resolve] 结果不算设备上报，
     * 否则未上报时导出会跟着一个假方数走。超宽值在这里原样返回，
     * 由 `ExportGeometryCatalog.followCells` 统一钳到每行上限。
     */
    fun reportedForExport(reportedCells: Int): Int? =
        reportedCells.takeIf { it in 1..MAX_REPORTED_CELLS }
}
