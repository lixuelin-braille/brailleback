/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 扫描 PDF 逐页识别的纯文本约定：
 * - 缓存文件名固定 pNNNN.txt（4 位补零，翻页时人眼/日志都能对上）；
 * - 整本拼文本时每页前加一行「第 N 页」，让读者能对上纸质页码；
 *   空页只留页码行，不编造「此页无内容」之类的解释。
 */

package com.linxi.brailleback.ocr

internal object PdfOcrPages {

    /** 0 起页号 → p0001.txt。 */
    fun cacheName(pageIndex: Int): String = "p%04d.txt".format(pageIndex + 1)

    /**
     * 把逐页结果拼成一本连续文本。
     *
     * 页与页之间空一行；页码行不带方括号，读屏和盲文都按普通句子读。
     */
    fun join(pages: List<Pair<Int, String>>): String = pages
        .sortedBy { it.first }
        .joinToString("\n\n") { (index, text) ->
            val body = text.trim()
            if (body.isEmpty()) "第 ${index + 1} 页" else "第 ${index + 1} 页\n$body"
        }

    /**
     * 已识别各页在拼合文本里的起点（0 起字符下标），按第 1、2、3……页顺序返回。
     *
     * 只认 [join] 自己写出的页码行：页与页之间空一行，所以除了第一页之外，
     * 页码行必须正好位于 `\n\n` 之后。这样正文里恰好出现一行“第 2 页”也不会抢着当页界。
     * 跳原 PDF 页码时用它查起点，不另存一套会跟正文走散的索引。
     */
    fun pageStarts(text: String): IntArray {
        val out = ArrayList<Int>()
        var pos = 0
        var expected = 1
        while (pos <= text.length) {
            val lineEnd = text.indexOf('\n', pos).let { if (it < 0) text.length else it }
            val line = text.substring(pos, lineEnd).trim()
            val atBoundary = pos == 0 ||
                (pos >= 2 && text[pos - 2] == '\n' && text[pos - 1] == '\n')
            if (atBoundary && line == "第 $expected 页") {
                out.add(pos)
                expected++
            }
            if (lineEnd >= text.length) break
            pos = lineEnd + 1
        }
        return out.toIntArray()
    }
}
