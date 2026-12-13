/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 乐谱文本 → 盲文：把抽取出来的正文里内嵌的 MusicXML（`<score-partwise>` 块）
 * 换成盲文点位，其余文字原样留着。
 *
 * 为什么要这一层：乐理教材、歌本、器乐教程多以「一段文字 + 一份 MusicXML」的形式入书
 * （`.docx` 嵌入、`.epub` 附件、`.md` 里直接贴）。文字要交给阅读器的中文翻译链路，
 * 盲文点位必须原样留着——再过一遍中文翻译会把点位当成普通字符翻掉，所以和数学通道
 * 同一个切分办法：点位段不碰，文字段照旧。
 *
 * 边界：只认整块 `<score-partwise>`/`<score-timewise>`；解析失败就原样返回该块，
 * 不把乐谱吞掉，也不静默留空（读屏用户至少还能听到原始标记并报告给作者）。
 */

package com.linxi.brailleback.music

/** 正文里的 MusicXML 块 → 盲文。 */
object MusicDocumentBraille {

    private const val BRAILLE_START = 0x2800
    private const val BRAILLE_END = 0x28FF

    private val OPEN_TAGS = listOf("score-partwise", "score-timewise")

    /**
     * 整篇文本转盲文：内嵌乐谱换成点位，其余原样。
     *
     * @param text 抽取后的纯文本（可含已是 U+2800–U+28FF 的点位）
     * @param cellsPerLine 每行方数，<=0 不折行
     */
    fun encode(
        text: String,
        dotsPerCell: Int = 6,
        cellsPerLine: Int = MusicBraille.DEFAULT_CELLS_PER_LINE,
    ): String {
        if (text.isEmpty()) return text
        val out = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            val hit = findScoreStart(text, index)
            val tail = if (hit == null) -1 else (findScoreEnd(text, hit) ?: -1)
            when {
                // 没有乐谱了：剩下的全是正文。
                hit == null -> {
                    out.append(text, index, text.length)
                    index = text.length
                }
                // 只有开头没有结尾：抽取时被截断，原样留着，别把正文吃掉。
                tail < 0 -> {
                    out.append(text, index, hit)
                    out.append(text, hit, text.length)
                    index = text.length
                }
                else -> {
                    out.append(text, index, hit)
                    out.append(encodeBlock(text.substring(hit, tail), dotsPerCell, cellsPerLine))
                    index = tail
                }
            }
        }
        return out.toString()
    }

    /** 乐谱块读不出来就原样返回：读屏用户至少能听到原始标记，而不是一片空白。 */
    @Suppress("SwallowedException")
    private fun encodeBlock(block: String, dotsPerCell: Int, cellsPerLine: Int): String = try {
        MusicBraille.encode(block, dotsPerCell, cellsPerLine).unicode
    } catch (e: IllegalArgumentException) {
        block
    }

    /** 找下一个乐谱块起点；带在前面的 `<?xml …?>` 一起算进块里。 */
    private fun findScoreStart(text: String, from: Int): Int? {
        var best = -1
        for (tag in OPEN_TAGS) {
            val at = text.indexOf("<$tag", from)
            if (at >= 0 && (best < 0 || at < best)) best = at
        }
        if (best < 0) return null
        val declaration = text.lastIndexOf("<?xml", best)
        if (declaration >= 0) {
            val close = text.indexOf("?>", declaration)
            if (close in declaration until best && text.substring(close + 2, best).isBlank()) return declaration
        }
        return best
    }

    /** 找块结尾（含闭合标签）；找不到返回 null。 */
    private fun findScoreEnd(text: String, start: Int): Int? {
        var best = -1
        for (tag in OPEN_TAGS) {
            val at = text.indexOf("</$tag", start)
            if (at >= 0 && (best < 0 || at < best)) best = at
        }
        if (best < 0) return null
        val close = text.indexOf('>', best)
        return if (close < 0) null else close + 1
    }

    /** 文本里是否含盲文点位（给上层判断要不要走这条通道）。 */
    fun containsBraille(text: String): Boolean =
        text.any { it.code in BRAILLE_START..BRAILLE_END }
}
