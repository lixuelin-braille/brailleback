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
}
