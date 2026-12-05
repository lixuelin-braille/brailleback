/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 盲汉翻译工具页的输入预处理与计数：纯逻辑、无 Android 依赖，便于 JVM 单测。
 *
 * 这一层只做三件事，翻译本身仍在 service 进程：
 * 1) 换行归一（粘贴的 Windows 文本带 \r，会把整段反译成多个换行）；
 * 2) 判方向前把 BRF 的 ASCII 盲文先转成 Unicode 盲文——反译引擎只认 U+2800 系列，
 *    直接喂 ASCII 会把 A-Z 当成「表外字符」原样留在输出里；
 * 3) 给出「共 N 方 / 共 N 字 / N 处不确定」这类可播报的计数，避免界面自己再算一遍。
 *
 * 判定口径复用 [BrailleFileDecoder.detectKind]，与阅读器打开文件时的分派完全一致：
 * 同一段文本在阅读器和这里必须被判成同一个类型，否则用户会看到「阅读器认得、
 * 翻译页认不得」的矛盾。
 */

package com.linxi.brailleback.translate

import com.linxi.brailleback.BrailleFileDecoder

internal object BrailleTextTranslate {

    /** Unicode 盲文区间与空方。 */
    private const val BRAILLE_FIRST = 0x2801
    private const val BRAILLE_LAST = 0x28FF
    private const val BRAILLE_BLANK = 0x2800

    /**
     * 译成汉字前的预处理。
     *
     * - 换行统一成 `\n`、去掉首尾空白；
     * - 若整段判成 Braille ASCII（BRF 风格），逐字按 NABCC 表转 Unicode 盲文。
     *   判定要求「0x20–0x5F 占 85% 以上且有 12% 以上非字母符号」，所以普通英文句
     *   不会被误转；真拿不准的混合文本按原样送进去，由反译把认不出的字符原样保留。
     */
    fun prepareBrailleInput(raw: String): String {
        val text = normalizeNewlines(raw).trim()
        if (text.isEmpty()) return ""
        return if (isAsciiBraille(text)) BrailleFileDecoder.toUnicodeBraille(text) else text
    }

    /**
     * 译成盲文前的预处理：只做换行归一与去首尾空白。
     *
     * 不在这一层改标点或空格——盲文表对空格、全角半角有自己的处理，
     * 界面替它做「聪明」的规整只会让输出与阅读器不一致。
     */
    fun prepareHanziInput(raw: String): String = normalizeNewlines(raw).trim()

    /** 这段文本是否应按 Braille ASCII（BRF）解读。 */
    fun isAsciiBraille(text: String): Boolean =
        BrailleFileDecoder.detectKind(text) == BrailleFileDecoder.ContentKind.ASCII

    /** 盲文方数：U+2801–U+28FF 的字符个数，空方与换行不计。 */
    fun cellCount(stream: String): Int {
        var n = 0
        for (c in stream) {
            if (c.code in BRAILLE_FIRST..BRAILLE_LAST) n++
        }
        return n
    }

    /** 汉字结果的可见字数：不计空白与换行，问号算一个字。 */
    fun charCount(hanzi: String): Int = hanzi.count { !it.isWhitespace() }

    /** 盲文流里是否全是空方（等价于「没有可显示的点位」）。 */
    fun hasAnyCell(stream: String): Boolean {
        for (c in stream) {
            val code = c.code
            if (code != BRAILLE_BLANK && code != '\n'.code && code != '\r'.code) return true
        }
        return false
    }

    private fun normalizeNewlines(raw: String): String =
        raw.replace("\r\n", "\n").replace('\r', '\n')
}
