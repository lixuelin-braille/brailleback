/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读器进度记忆：按文件 URI 存/取字符偏移，重读失败回落到提示态。
 * 同包扩展函数，状态字段仍留在 BrailleReaderActivity；不引入 DI 框架。
 */

package com.linxi.brailleback

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 进度写盘去抖窗（毫秒）：滚屏连续换页时不每翻一页就落一次 SharedPreferences。 */
private const val SAVE_PROGRESS_DEBOUNCE_MS = 900L

internal fun BrailleReaderActivity.saveProgress() {
        if (mStream.isEmpty()) return
        progressSaveJob?.cancel()
        // 延时不走裸 Handler：Activity 销毁时 lifecycleScope 自动取消。
        progressSaveJob = lifecycleScope.launch {
            delay(SAVE_PROGRESS_DEBOUNCE_MS)
            writeProgressNow()
        }
    }

/** 离开页面等时机立即落盘：取消待触发的去抖任务，直接写一次。 */
internal fun BrailleReaderActivity.flushProgress() {
        progressSaveJob?.cancel()
        progressSaveJob = null
        writeProgressNow()
    }

/**
 * 单本书位置在偏好里的键。
 *
 * 位置必须按书分开存：只留「最近一本」一个槽时，读 B 书会把 A 书的进度
 * 顶掉，回头再开 A 就是从第 1 页 —— 对一本长书来说等于白读。
 */
internal fun perBookOffsetKey(uri: String): String = "off_$uri"

/**
 * 进度该记在哪个 uri 上：有「原书 uri」（扫描件分批时的 PDF）就用它，
 * 否则用当前打开的正文 uri。临时 txt 每批一换，按它记等于每批从第 1 页重来。
 */
internal fun progressKeyUri(fileUri: String, logicalUri: String?): String = logicalUri ?: fileUri

/**
 * 单本书「阅读流总长」在偏好里的键。
 *
 * 只存偏移算不出百分比（书架要念「已读 68%」），所以总长必须跟偏移同一次落盘。
 * 老数据没有这个键：读出来 total=0，[readPercent] 判为「无百分比」，
 * 宁可不念，也不念一个错的百分比。
 */
internal fun perBookTotalKey(uri: String): String = "tot_$uri"

/** 单本书续读点附近的非空盲文锚点（内容片段）。 */
internal fun perBookAnchorKey(uri: String): String = "anc_$uri"

private const val ANCHOR_CELLS = 24
private const val ANCHOR_SEARCH_RADIUS = 4096

private fun isAnchorBlank(c: Char): Boolean =
    c == '\n' || c == '\r' || c == '\u2800' || c.isWhitespace()

/**
 * 从续读位置往后抓一小段「非空盲文内容」作为锚点。
 *
 * 重排版（换屏宽、换方数）只改变空方/换行插在哪里，不改动非空盲文字符的先后顺序。
 * 所以锚点里跳过空方和换行，换一个排版宽度后再按它找回同一个字。
 */
internal fun progressAnchorAt(stream: CharSequence, offset: Int): String {
    if (stream.isEmpty()) return ""
    var i = offset.coerceIn(0, stream.length - 1)
    while (i < stream.length && isAnchorBlank(stream[i])) i++
    if (i >= stream.length) return ""
    val out = StringBuilder(ANCHOR_CELLS)
    while (i < stream.length && out.length < ANCHOR_CELLS) {
        val c = stream[i]
        if (!isAnchorBlank(c)) out.append(c)
        i++
    }
    return out.toString()
}

/**
 * 续读时把旧偏移校回当前流里的同一个字。
 *
 * 若排版宽度和保存时不同，旧偏移数值会落在前/后几个字上（用户感觉「差几个字」）。
 * 在旧偏移附近的内容串里找保存的锚点；找到哪个位置，就以那个位置作为新偏移。
 * 锚点找不到（老数据没有锚点、或正文真的被改过）时原样返回旧偏移。
 */
internal fun resolveProgressOffset(stream: CharSequence, savedOffset: Int, anchor: String): Int {
    if (stream.isEmpty()) return 0
    val saved = savedOffset.coerceIn(0, stream.length)
    if (anchor.isEmpty()) return saved
    val start = maxOf(0, saved - ANCHOR_SEARCH_RADIUS)
    val end = minOf(stream.length,
        saved + ANCHOR_SEARCH_RADIUS + anchor.length * 4)
    val content = StringBuilder()
    val raw = ArrayList<Int>()
    for (i in start until end) {
        val c = stream[i]
        if (!isAnchorBlank(c)) {
            content.append(c)
            raw.add(i)
        }
    }
    val contentStr = content.toString()
    var from = 0
    var best = -1
    var bestDist = Int.MAX_VALUE
    while (from <= contentStr.length - anchor.length) {
        val at = contentStr.indexOf(anchor, from)
        if (at < 0) break
        val candidate = raw[at]
        val dist = kotlin.math.abs(candidate - saved)
        if (dist < bestDist) {
            best = candidate
            bestDist = dist
        }
        from = at + 1
    }
    return if (best >= 0) best else saved
}

internal fun BrailleReaderActivity.savedProgressAnchor(): String {
    val uri = mFileUri?.toString() ?: return ""
    return getSharedPreferences(BrailleReaderActivity.PREFS_NAME, Context.MODE_PRIVATE)
        .getString(perBookAnchorKey(uri), "") ?: ""
}

/**
 * 阅读百分比（0..100）：`offset / total` 向下取整，未读完封顶 99。
 *
 * 口径是「当前阅读流」而不是原文件字符数：换字号、换盲文表、换点显器方数都会让
 * 流长变化，同一本书的百分比因此会跳。这是已知取舍 —— 要做到跨设置稳定，得存原文
 * 位置并在每次重排后重新映射，成本远大于收益，暂时不修。
 *
 * 返回 null 表示「说不出百分比」：没有总长（老数据 / 刚打开 / 空文件）或还在开头
 * （读 0% 对用户没有信息量，不如不念）。只有 offset 真的到流末尾才返回 100。
 */
internal fun readPercent(offset: Int, total: Int): Int? {
    if (total <= 0 || offset <= 0) return null
    if (offset >= total) return 100
    // 用 Long 乘：长书（几十万字符）乘 100 不会溢出 Int。
    return (offset.toLong() * 100L / total).toInt().coerceAtMost(99)
}

/** 读某本书的百分比给书架朗读用；null = 没有可用进度。 */
internal fun readProgressPercent(context: Context, uri: String): Int? {
    val offsets = readProgressOffsets(context, uri)
    return readPercent(offsets.read, offsets.total)
}

/** 一本书的原始进度（已读方数 / 总方数）；书架要念「已读 340/1200 方」就得拿到方数本身。 */
internal data class ProgressOffsets(val read: Int, val total: Int)

internal fun readProgressOffsets(context: Context, uri: String): ProgressOffsets {
    val prefs = context.getSharedPreferences(
        BrailleReaderActivity.PREFS_NAME, Context.MODE_PRIVATE)
    return ProgressOffsets(
        read = prefs.getInt(perBookOffsetKey(uri), 0),
        total = prefs.getInt(perBookTotalKey(uri), 0),
    )
}

/**
 * 这次保存该记哪个阅读流偏移。
 *
 * 用户按定位键把光标放在本屏某一方时，mRoutedCursorOffset 才是他指定的续读起点；
 * 否则按 mOffset（当前屏起始/翻页、翻行停下的位置）。统一钳在有效范围内。
 */
internal fun BrailleReaderActivity.currentProgressOffset(): Int {
    val routed = mRoutedCursorOffset
    val offset = if (routed >= 0 && routed <= maxOffset()) routed else mOffset
    return offset.coerceIn(0, maxOffset())
}

private fun BrailleReaderActivity.writeProgressNow() {
        if (mSkipProgressSave) return
        if (mStream.isEmpty()) return
        val resumeOffset = currentProgressOffset()
        val anchor = progressAnchorAt(mStream, resumeOffset)
        val uriStr = mFileUri?.toString()
        val editor = getSharedPreferences(BrailleReaderActivity.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            // 最近一本仍记一份：阅读器单独打开（不带 uri）时靠它续读。
            .putString(BrailleReaderActivity.KEY_URI, uriStr)
            .putInt(BrailleReaderActivity.KEY_OFFSET, resumeOffset)
        if (uriStr != null) {
            editor.putInt(perBookOffsetKey(uriStr), resumeOffset)
            // 总长与偏移同一次写入：分开写会出现「偏移新、总长旧」的错百分比。
            editor.putInt(perBookTotalKey(uriStr), mStream.length)
            if (anchor.isNotEmpty()) editor.putString(perBookAnchorKey(uriStr), anchor)
        }
        // 扫描件分批：正文在临时 txt 上，进度要按原书（PDF）也存一份，
        // 否则下一批打开又从第 1 页开始、书架上永远 0%。
        val keyUri = mProgressKeyUri
        if (keyUri != null && keyUri != uriStr) {
            editor.putInt(perBookOffsetKey(keyUri), resumeOffset)
            editor.putInt(perBookTotalKey(keyUri), mStream.length)
            if (anchor.isNotEmpty()) editor.putString(perBookAnchorKey(keyUri), anchor)
        }
        editor.apply()
    }

/**
 * 外部打开的书确认保存后，把进度、总长、锚点和书签从暂存 URI 迁到长期 URI。
 * 两边键都按单本书各自独立，逐个改名即可，不丢读到的位置。
 */
internal fun BrailleReaderActivity.migrateProgressKeys(oldUri: Uri, newUri: Uri) {
        val old = oldUri.toString()
        val new = newUri.toString()
        if (old == new) return
        val prefs = getSharedPreferences(BrailleReaderActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        var changed = false
        if (prefs.getString(BrailleReaderActivity.KEY_URI, null) == old) {
            editor.putString(BrailleReaderActivity.KEY_URI, new)
            changed = true
        }
        for (key in prefs.all.keys.toList()) {
            val prefix = PER_BOOK_KEY_PREFIXES.firstOrNull { key == it + old } ?: continue
            when (val value = prefs.all[key]) {
                is Int -> editor.putInt(prefix + new, value)
                is Long -> editor.putLong(prefix + new, value)
                is Float -> editor.putFloat(prefix + new, value)
                is Boolean -> editor.putBoolean(prefix + new, value)
                is String -> editor.putString(prefix + new, value)
                is Set<*> -> editor.putStringSet(prefix + new, value.filterIsInstance<String>().toSet())
            }
            editor.remove(key)
            changed = true
        }
        if (changed) editor.apply()
    }

/** 外部打开后取消保存：清掉暂存 URI 的进度、锚点和书签，不留半截记录。 */
internal fun BrailleReaderActivity.clearProgressKeys(uri: Uri) {
        val target = uri.toString()
        val prefs = getSharedPreferences(BrailleReaderActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        var changed = false
        if (prefs.getString(BrailleReaderActivity.KEY_URI, null) == target) {
            editor.remove(BrailleReaderActivity.KEY_URI)
                .remove(BrailleReaderActivity.KEY_OFFSET)
            changed = true
        }
        for (key in prefs.all.keys.toList()) {
            if (PER_BOOK_KEY_PREFIXES.any { key == it + target }) {
                editor.remove(key)
                changed = true
            }
        }
        if (changed) editor.apply()
    }

private val PER_BOOK_KEY_PREFIXES = listOf("off_", "tot_", "anc_", "bm_")

internal fun BrailleReaderActivity.restoreProgress() {
        val prefs = getSharedPreferences(BrailleReaderActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val uriStr = prefs.getString(BrailleReaderActivity.KEY_URI, null) ?: return
        val uri = try {
            Uri.parse(uriStr)
        } catch (e: Exception) {
            return
        }
        try {
            val savedOffset = prefs.getInt(BrailleReaderActivity.KEY_OFFSET, 0)
            loadBytes(uri, resetPosition = true, targetOffset = savedOffset)
            mFileUri = uri
            showPage()
        } catch (e: Exception) {
            // 文件已被删除或权限失效：清空进度，回落到提示态；先告诉用户进度没还原成。
            notifyUser(R.string.braille_reader_progress_restore_failed, Toast.LENGTH_LONG)
            mStream = ""
            mRawScreenHistory.clear()
            mOffset = 0
            mPageOffsets = intArrayOf()
            mPageUnit = -1
            mFileUri = null
            prefs.edit().remove(BrailleReaderActivity.KEY_URI).remove(BrailleReaderActivity.KEY_OFFSET).apply()
        }
    }
