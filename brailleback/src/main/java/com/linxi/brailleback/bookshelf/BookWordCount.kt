/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 书架总字数口径（纯 JVM）：
 *
 * 「字数」只统计正文里的非空白、非控制字符——汉字、字母、数字、标点都算 1 个字，
 * 空格、换行、制表等排版空白不算。盲文点位文件（brf/brl/bdo/bdoc）、乐谱、
 * 以及内容被识别为盲文的文件不算字数：它们统计的不是「看得懂的字」，
 * 给一个数反而会误导。
 */

package com.linxi.brailleback.bookshelf

import java.io.Reader

/** 导入时就能安全直接数正文的纯文本后缀（容器格式留到阅读器解析时再算）。 */
private val PLAIN_TEXT_EXT = setOf("txt", "text", "md", "markdown")

/** 永远不算字数的后缀：盲文点位与乐谱。 */
private val NEVER_COUNT_EXT = setOf(
    "brf", "brl", "bdo", "bdoc", "brlux", "musicxml", "xml", "mxl",
)

internal object BookWordCount {

    /** 单次统计的字符数上限：超过就不缓存，宁可省略也不缓存一个截断数。 */
    const val MAX_COUNTABLE_CHARS: Int = 50_000_000

    /** 是否是可以边读边数的纯文本（批量导入后台用）。 */
    fun isPlainTextExt(ext: String): Boolean = ext.lowercase() in PLAIN_TEXT_EXT

    /** 格式本身是否允许展示字数（盲文/乐谱直接排除）。 */
    fun isCountableFormat(ext: String): Boolean = ext.lowercase() !in NEVER_COUNT_EXT

    /** 统计字符串：只计非空白、非控制字符。超过上限返回 null（不缓存假数）。 */
    fun count(text: CharSequence): Int? {
        if (text.length > MAX_COUNTABLE_CHARS) return null
        var n = 0
        for (ch in text) {
            if (!ch.isWhitespace() && !ch.isISOControl() && ch != '\uFEFF') n++
        }
        return n
    }

    /** 流式统计 Reader（导入纯文本用）：不把整本书读进内存，超上限返回 null。 */
    fun count(reader: Reader): Int? {
        val buf = CharArray(8192)
        var total = 0
        var n = 0
        while (true) {
            val read = reader.read(buf)
            if (read <= 0) break
            total += read
            if (total > MAX_COUNTABLE_CHARS) return null
            for (i in 0 until read) {
                val ch = buf[i]
                if (!ch.isWhitespace() && !ch.isISOControl() && ch != '\uFEFF') n++
            }
        }
        return n
    }

    /** 书架文案只在有正数时展示「N 字」；0 或 null 都省略，不念假数。 */
    fun displayCount(count: Int?): Int? = count?.takeIf { it > 0 }
}
