/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 读屏焦点 → 阅读器位置的小桥：
 * 盲文服务收到无障碍焦点事件时，从 Compose 节点暴露的 testTag
 * （reader-segment-N）取出当前焦点段下标，交给前台阅读器同步 mOffset。
 * 只在自家包名的事件上工作，不影响外部 App。
 */

package com.linxi.brailleback

import android.view.accessibility.AccessibilityEvent

internal object ReaderFocusBridge {
    const val TAG_PREFIX = "reader-segment-"
    /** 查找结果列表条目的标签前缀；读屏挪到第 N 条时用它通知阅读器预览第 N 处。 */
    const val FIND_TAG_PREFIX = "reader-find-"

    @Volatile
    var listener: ((Int, CharSequence?, Int) -> Unit)? = null

    private val indexRegex = Regex("""reader-segment-(\d+)$""")
    private val findRegex = Regex("""reader-find-(\d+)$""")

    fun segmentIndexFromTag(tag: String?): Int {
        if (tag.isNullOrEmpty()) return -1
        return indexRegex.find(tag)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: -1
    }

    /**
     * 查找结果条目下标；没有命中标签返回 -1。
     * 为了沿用原来的三元回调，查找下标编码成 -2 - 下标（0 → -2），
     * 和「没有标签」的 -1 区分开。
     */
    fun findIndexFromTag(tag: String?): Int {
        if (tag.isNullOrEmpty()) return -1
        val n = findRegex.find(tag)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: return -1
        return -2 - n
    }

    fun dispatch(event: AccessibilityEvent, ownPackage: String) {
        if (event.packageName?.toString() != ownPackage) return
        val type = event.eventType
        if (type != AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED &&
            type != AccessibilityEvent.TYPE_VIEW_FOCUSED &&
            type != AccessibilityEvent.TYPE_VIEW_HOVER_ENTER) {
            return
        }
        val source = event.source ?: return
        val tag = source.viewIdResourceName
        val segment = segmentIndexFromTag(tag)
        val index = if (segment >= 0) segment else findIndexFromTag(tag)
        val text = source.text ?: event.text?.joinToString("")
        if (index != -1 || !text.isNullOrEmpty()) listener?.invoke(index, text, type)
    }
}
