/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 书内查找的纯函数核心：在一段**明眼原文**里找出查询词的所有出现位置。
 * 纯 JVM、不碰 Android，规则可单测；阅读器只负责把命中的原文字下标换成
 * 盲文流偏移（见 SourceCellIndex）。
 *
 * 口径（改之前先想清楚，调用方按这些前提写）：
 *  - 大小写不敏感**只做 ASCII 折叠**（A-Z → a-z），中文等非 ASCII 字符按原样比较；
 *  - 不做正则、不做整词匹配，"的重" 也会命中 "重重"；
 *  - 允许重叠："重重" 在 "重重重" 里算 2 处（每次命中后只前进 1 个字符）；
 *  - 空查询返回空结果；
 *  - 命中数超过 [MAX_HITS] 只保留前 [MAX_HITS] 处，并在 [FindResult.truncated] 标记，
 *    避免一本大书里搜一个常用字就生成几十万条命中把界面和内存拖死。
 */

package com.linxi.brailleback.search

/** 一处命中。[index] 是 0 基序号；[charOffset] 是命中首字在原文里的下标。 */
data class FindHit(
    val index: Int,
    val charOffset: Int,
    val contextBefore: String,
    val contextAfter: String,
)

/** 一次查找的结果：命中列表 + 是否因超过上限被截断。 */
data class FindResult(
    val hits: List<FindHit>,
    val truncated: Boolean,
)

object FindHits {

    /** 单次最多返回多少处；再多对读屏用户也没有意义，还会拖慢列表构建。 */
    const val MAX_HITS = 500

    /** 前后文默认各取多少字。 */
    const val DEFAULT_CONTEXT_CHARS = 20

    /**
     * 查找 [query] 在 [sourceText] 中的所有出现位置。
     *
     * @param contextChars 每处前后各截多少字作为听读上下文；负数按 0 处理。
     */
    fun find(
        sourceText: CharSequence,
        query: String,
        contextChars: Int = DEFAULT_CONTEXT_CHARS,
    ): FindResult {
        if (query.isEmpty() || sourceText.length == 0 || query.length > sourceText.length) {
            return FindResult(emptyList(), false)
        }
        val ctx = contextChars.coerceAtLeast(0)
        val hits = ArrayList<FindHit>(minOf(MAX_HITS, 64))
        var truncated = false
        val lastStart = sourceText.length - query.length
        var i = 0
        while (i <= lastStart) {
            if (matchesAt(sourceText, i, query)) {
                if (hits.size >= MAX_HITS) {
                    truncated = true
                    break
                }
                hits.add(
                    FindHit(
                        index = hits.size,
                        charOffset = i,
                        contextBefore = context(sourceText, i - ctx, i),
                        contextAfter = context(
                            sourceText, i + query.length, i + query.length + ctx),
                    )
                )
                // 允许重叠：只前进一个字符，而不是跳过整段查询词。
                i++
            } else {
                i++
            }
        }
        return FindResult(hits, truncated)
    }

    /** 只要命中列表的便捷入口；截断标志请用 [find]。 */
    fun hits(
        sourceText: CharSequence,
        query: String,
        contextChars: Int = DEFAULT_CONTEXT_CHARS,
    ): List<FindHit> = find(sourceText, query, contextChars).hits

    /** 逐字符比较，ASCII 字母两侧都折成小写；其余字符原样比较。 */
    private fun matchesAt(text: CharSequence, start: Int, query: String): Boolean {
        for (j in query.indices) {
            if (foldAscii(text[start + j]) != foldAscii(query[j])) return false
        }
        return true
    }

    private fun foldAscii(c: Char): Char =
        if (c in 'A'..'Z') (c.code + 32).toChar() else c

    /**
     * 取一段上下文：换行/制表符折成空格（读屏念出来是停顿而不是「换行」），
     * 首尾空白去掉；范围越界自动钳住。
     */
    private fun context(text: CharSequence, from: Int, to: Int): String {
        val start = from.coerceAtLeast(0)
        val end = to.coerceAtMost(text.length)
        if (start >= end) return ""
        val sb = StringBuilder(end - start)
        for (i in start until end) {
            when (val c = text[i]) {
                '\n', '\r', '\t' -> sb.append(' ')
                else -> sb.append(c)
            }
        }
        return sb.toString().trim()
    }
}
