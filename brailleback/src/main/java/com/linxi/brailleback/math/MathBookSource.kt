/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 题目文档 → 「虚拟书」：把整篇题目文本编成阅读器能直接吃的三件套
 * （原文、盲文流、逐格源下标），书籍阅读的翻页 / 目录 / 进度 / 书签因此全部复用，
 * 不再单独维护一套数学阅读页。
 *
 * 同步单位是「块」＝原文的一行（题干、选项、公式各算一行）。一块的所有盲文格都
 * 挂到该行行首这一个源下标上：屏幕只显示原文（一行),点显器只吃盲文，两边不必
 * 逐字对齐；阅读器遇到「映射塌缩」本来就按整行原文补齐（见 ReaderSourceModel）。
 *
 * 边界：不重排、不折行（折行交给 BrailleFileDecoder 按方宽分页），不改换行数——
 * MathDocumentBraille.encode 只按源文本的 '\n' 出 '\n'，所以输出行与源行一一对应。
 */

package com.linxi.brailleback.math

/** 一本题目「虚拟书」：原文、盲文流与逐格源下标。 */
internal data class MathBook(
    /** 翻译前原文，屏幕显示与屏幕取字都用它。 */
    val sourceText: String,
    /** 盲文流：U+2800–U+28FF 与 '\n'，直接交给阅读器。 */
    val brailleText: String,
    /** 与盲文流里每个非换行字符一一对应的源下标（块首）。 */
    val cellPositions: IntArray,
    /** 原文非空但一个方都没出成的行数（整行没译出来，给用户报一句）。 */
    val emptyLines: Int,
    /** 行内公式候选段未译出的个数（05-04，定位用）。 */
    val failedCount: Int = 0,
    /** 首个未译候选段的开头样本（05-04，定位用；可空）。 */
    val failedSample: String? = null,
)

internal object MathBookSource {

    private const val BRAILLE_START = 0x2800
    private const val BRAILLE_END = 0x28FF

    /**
     * 编成一本书。
     *
     * @param text 抽取出来的整篇纯文本（可含已是盲文点位的行，如 Word 公式域）
     * @param provider 汉字翻译提供者；null 或翻译为空时该段原样保留
     * @param dotsPerCell 6 或 8
     */
    fun build(text: String, provider: ChineseBrailleProvider?, dotsPerCell: Int = 6): MathBook {
        val source = text.replace("\r\n", "\n").replace('\r', '\n')
        if (source.isEmpty()) return MathBook("", "", IntArray(0), 0)
        val report = MathDocumentBraille.encodeWithReport(source, provider, dotsPerCell)
        val braille = report.text
        val sourceLines = source.split('\n')
        val brailleLines = braille.split('\n')
        val positions = ArrayList<Int>(braille.length)
        var lineStart = 0
        var emptyLines = 0
        for (i in sourceLines.indices) {
            // 行数由构造保证一致；万一对不上（上游以后改了换行口径），
            // 后面的行统一挂到文末，屏幕取字最多显示末行，不会越界。
            val brLine = if (i < brailleLines.size) brailleLines[i] else ""
            var cells = 0
            for (ch in brLine) {
                if (ch == '\n') continue
                positions.add(lineStart)
                if (ch.code in BRAILLE_START..BRAILLE_END) cells++
                // 行内公式与文字之间的分隔空格也算一格：点显器上就是空方。
                if (ch == ' ') cells++
            }
            if (sourceLines[i].isNotBlank() && cells == 0) emptyLines++
            lineStart += sourceLines[i].length + 1
        }
        return MathBook(
            sourceText = source,
            brailleText = braille,
            cellPositions = positions.toIntArray(),
            emptyLines = emptyLines,
            failedCount = report.failedCount,
            failedSample = report.failedSample,
        )
    }
}
