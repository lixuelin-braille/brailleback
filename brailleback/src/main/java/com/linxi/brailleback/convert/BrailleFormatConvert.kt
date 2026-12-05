/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 盲文格式转换：Unicode 盲文（U+2800 系列）、BRF 的 ASCII 盲文（NABCC）、
 * 阳光 PUA 盲文（U+E234..U+E273）三向互转。纯逻辑、无 Android 依赖，可 JVM 单测。
 *
 * 规矩：
 * - 一切转换都先落到 Unicode 盲文，再从 Unicode 出目标格式。这样三种格式只需维护
 *   两条边（Unicode↔X），而不是三条互转边，也不会出现「BRF 直转 PUA 走样」。
 * - 转不出来的一方**原样保留**并计数，不静默折成六点、不丢点：
 *   7/8 点在 BRF 与阳光表里都没有（BRF 的 NABCC 只覆盖 0..63，阳光只到 63）。
 * - 行尾补位空方按行清掉并计数：那是原书按固定方数凑满留下的，对读屏和刻印都没用。
 * - 换行统一成 \n；只有输出 BRF 时再写成 CRLF（刻印机与记事本设备按 CRLF 认行）。
 */

package com.linxi.brailleback.convert

import com.linxi.brailleback.BrailleFileDecoder

/** 三种可互转的盲文表示。 */
internal enum class BrailleFormat {
    /** 标准 Unicode 盲文，一方一个 U+2800..U+28FF 字符。 */
    UNICODE,

    /** BRF 的 Braille ASCII（NABCC），0x20..0x5F，空方是普通空格。 */
    BRF,

    /** 中国盲文图书馆/阳光读屏的私用区盲文，U+E234..U+E273。 */
    SUNSHINE,
}

/** 转换结果：[text] 是目标格式文本，其余是可播报的统计。 */
internal data class ConvertOutcome(
    val text: String,
    val cells: Int,
    val eightDot: Int,
    val plainChars: Int,
    val trimmedBlanks: Int,
)

internal object BrailleFormatConvert {

    private const val BRAILLE_FIRST = 0x2801
    private const val BRAILLE_LAST = 0x28FF
    private const val BRAILLE_BLANK = 0x2800

    /**
     * 认出输入是哪种格式；认不出返回 null（界面按 Unicode 处理并明说认不出）。
     *
     * 顺序：先阳光 PUA（三不沾，不先判会落进 TEXT），再 Unicode 盲文区，
     * 最后 BRF。
     *
     * **BRF 这一步没有沿用 `detectKind`**：那边的 ASCII 判定要求「非字母符号
     * 占比 > 0.12」，用来区分明眼英文正文与 BRF 长文；可工具箱里用户是主动
     * 来转换的，最典型的输入就是 `HELLO`、`#A` 这种**纯字母短串**，用那条启发式
     * 会一律判成「不是盲文」，转换直接失效。这里换成结构判定：去掉换行后
     * 每个字符都落在 NABCC 的 0x20..0x5F（大写字母、数字、常用标点、空格），
     * 就认 BRF——普通英文句子必然含小写字母（0x61..0x7A），不会误判。
     */
    fun detect(raw: String): BrailleFormat? {
        val text = normalizeNewlines(raw).trim()
        if (text.isEmpty()) return null
        if (BrailleFileDecoder.isSunshinePua(text)) return BrailleFormat.SUNSHINE
        if (BrailleFileDecoder.detectKind(text) == BrailleFileDecoder.ContentKind.BRAILLE) {
            return BrailleFormat.UNICODE
        }
        return if (looksLikeBrf(text)) BrailleFormat.BRF else null
    }

    /** 把 [raw] 转成 [target]。认不出来的一律当 Unicode（界面会先播报「认不出」）。 */
    fun convert(raw: String, target: BrailleFormat): ConvertOutcome {
        val source = normalizeNewlines(raw).trim()
        val unicode = toUnicode(source)
        val trimmed = trimTrailingBlanks(unicode)
        val stats = statsOf(trimmed.text)
        val body = when (target) {
            BrailleFormat.UNICODE -> trimmed.text
            BrailleFormat.BRF -> toBrf(trimmed.text)
            BrailleFormat.SUNSHINE -> BrailleFileDecoder.unicodeToSunshine(trimmed.text)
        }
        return ConvertOutcome(
            text = if (target == BrailleFormat.BRF) toCrlf(body) else body,
            cells = stats.cells,
            eightDot = stats.eightDot,
            plainChars = stats.plainChars,
            trimmedBlanks = trimmed.removed,
        )
    }

    // ------------------------------------------------------------------ 内部

    private data class Trimmed(val text: String, val removed: Int)

    private data class Stats(val cells: Int, val eightDot: Int, val plainChars: Int)

    /** 三种源格式统一落到 Unicode：阳光先解 PUA，BRF 按 NABCC 逐字转，Unicode 原样。 */
    private fun toUnicode(text: String): String = when {
        BrailleFileDecoder.isSunshinePua(text) -> BrailleFileDecoder.sunshineToUnicode(text)
        BrailleFileDecoder.detectKind(text) == BrailleFileDecoder.ContentKind.BRAILLE -> text
        looksLikeBrf(text) -> BrailleFileDecoder.toUnicodeBraille(text)
        else -> text
    }

    /**
     * 结构判定：去掉换行/制表后，每个字符都落在 NABCC 的 0x20..0x5F 就当 BRF。
     * 判据与 [detect] 同一套，避免「识别成 BRF 却按 TEXT 不转」这种自相矛盾。
     */
    private fun looksLikeBrf(text: String): Boolean {
        var n = 0
        for (c in text) {
            when (c) {
                '\n', '\r', '\t' -> Unit
                else -> {
                    if (c.code !in 0x20..0x5F) return false
                    n++
                }
            }
        }
        return n > 0
    }

    /**
     * 逐行清掉行尾空方（Unicode 的 U+2800、BRF 的普通空格都算）。
     * 行首缩进是内容（靠空方表达层级），只动行尾；
     * 整行只有缩进的行清完就是空行，那正是原书的分段信号，保留。
     */
    private fun trimTrailingBlanks(text: String): Trimmed {
        var removed = 0
        val out = text.split('\n').joinToString("\n") { line ->
            var end = line.length
            while (end > 0 && (line[end - 1].code == BRAILLE_BLANK || line[end - 1] == ' ')) end--
            removed += line.length - end
            line.substring(0, end)
        }
        return Trimmed(out, removed)
    }

    /** Unicode → NABCC。空方写普通空格；7/8 点或表外点位原样保留（不丢点）。 */
    private fun toBrf(unicode: String): String {
        val sb = StringBuilder(unicode.length)
        for (c in unicode) {
            val code = c.code
            when {
                code == BRAILLE_BLANK -> sb.append(' ')
                code in BRAILLE_FIRST..BRAILLE_LAST -> {
                    val ascii = BrailleFileDecoder.dotsToAscii(code - BRAILLE_BLANK)
                    sb.append(ascii ?: c)
                }
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun toCrlf(text: String): String = text.replace("\n", "\r\n")

    private fun statsOf(unicode: String): Stats {
        var cells = 0
        var eight = 0
        var plain = 0
        for (c in unicode) {
            val code = c.code
            when {
                code in BRAILLE_FIRST..BRAILLE_LAST -> {
                    cells++
                    if (code - BRAILLE_BLANK >= 64) eight++
                }
                c.isWhitespace() -> Unit
                // 只算「表里表达不了的明眼字符」（汉字、全角标点等）。
                // BRF 的 A-Z / 数字 / 半角标点不在此列：它们本来就是盲文字符。
                code > 0x7F -> plain++
            }
        }
        return Stats(cells, eight, plain)
    }

    private fun normalizeNewlines(raw: String): String =
        raw.replace("\r\n", "\n").replace('\r', '\n')
}
