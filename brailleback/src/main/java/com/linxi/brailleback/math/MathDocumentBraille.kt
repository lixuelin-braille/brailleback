/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 题目文档 → 盲文：把电子书抽取出来的整篇文字，按三类分开处理——已经是盲文点位的、
 * 看起来像公式的、剩下的自然语言文字。
 *
 * 为什么要这一层：`.docx` / `.epub` / `.md` 走的是阅读器同一套抽取器
 * （[EbookTextExtractor]），里面的 Word 公式域由它转成盲文点位插进正文，剩下的
 * 题干、选项、单位全是汉字。汉字要交给阅读器的翻译链路（[ChineseBrailleProvider]），
 * 盲文点位必须原样留着——再过一遍中文翻译会把点位当成普通字符翻掉。
 *
 * 第三类是本类的另一半活：教辅里的公式大多是手打/粘贴的纯文本（`2H2+O2=2H2O`、
 * `ρ=m/V`、`20℃`），抽取器认不出来，以前整段落进中文翻译逐字翻，数号、下标、
 * 化学元素号全丢。所以在一段文字里先切出「公式候选段」，逐条试 [MathBraille]
 * （内部先试化学通道），试成功才用点位替换，试不成功原样退回文字线。
 *
 * 边界：不做排版重排、不认 Markdown 语法、不改抽取结果里的换行；判定保守——
 * 只有出现明确数学标记（`=`、`^`、`×`、`°`、希腊字母、上下标、`x/y` 形态、
 * 或「两个以上大写字母+数字」的化学式形态）才动手，页码 `P12`、图号 `2-1`
 * 这类保持文字线；没有注入提供者（JVM 单测、或翻译服务不可用）时文字原样保留。
 */

package com.linxi.brailleback.math

object MathDocumentBraille {

    private const val BRAILLE_START = 0x2800
    private const val BRAILLE_END = 0x28FF

    /** 行内公式候选段长度上限：比这更长的「公式」多半是整行文字，不试。 */
    private const val MAX_INLINE_LEN = 60

    /** 明确的数学标记，命中其一才考虑走公式通道。宁可少转，不可乱转。 */
    private const val STRONG_MARKS = "=<>^_−×÷·±°℃%√∛≤≥≠≈∞→←⇌↑↓∠⊥∥△≌∽∪∩∈∑∫"

    /** 公式候选段允许出现的其余字符（不含空格，空格由 [formulaEnd] 单独判断）。 */
    /**
     * 公式候选段允许出现的其余字符（不含空格，空格由 [formulaEnd] 单独判断）。
     * 末尾的 U+0304 是平均数上划线（`x̄`），跟着字母走也算公式内部；
     * 分号是大括号方程组 / 不等式组的行分隔（`{x+y=5; x-y=1}`）。
     */
    private const val FORMULA_SIGNS = "+-*/().,:;|[]{}'′″\u0304"

    /** 希腊字母（小写 ω 之前的连号区间，含大写）。 */
    private const val GREEK_START = '\u0391'
    private const val GREEK_END = '\u03C9'

    /** 上下标数字：「10⁻³」「m²」靠它触发公式通道。 */
    private const val SUPERSCRIPTS = "⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻"

    /** 分数形态：`1/2`、`v=s/t` 里的 `s/t`。 */
    private val FRACTION = Regex("""[0-9A-Za-z]\s*/\s*[0-9A-Za-z]""")

    /** 化学式形态：单 token、无运算符；另要求两个以上大写字母（排除 `P12`、`A4`）。 */
    private val CHEM_SHAPE = Regex("""[A-Za-z][A-Za-z0-9()]*""")

    /**
     * 整篇文档转盲文。
     *
     * @param text 抽取后的纯文本（可含已是 U+2800–U+28FF 的盲文点位）
     * @param provider 汉字翻译提供者；null 或翻译结果为空时该段原样保留
     * @param dotsPerCell 6 或 8，交给 [MathBraille]
     */
    fun encode(text: String, provider: ChineseBrailleProvider?, dotsPerCell: Int = 6): String {
        if (text.isEmpty()) return text
        val out = StringBuilder(text.length)
        val run = StringBuilder()
        for (ch in text) {
            when {
                ch == '\n' -> {
                    emitMixed(run, out, provider, dotsPerCell)
                    out.append('\n')
                }
                ch.code in BRAILLE_START..BRAILLE_END -> {
                    emitMixed(run, out, provider, dotsPerCell)
                    out.append(ch)
                }
                else -> run.append(ch)
            }
        }
        emitMixed(run, out, provider, dotsPerCell)
        return out.toString()
    }

    /** 一段连续普通文字：切成文字段与公式候选段，分别出方。 */
    private fun emitMixed(
        run: StringBuilder,
        out: StringBuilder,
        provider: ChineseBrailleProvider?,
        dots: Int,
    ) {
        if (run.isEmpty()) return
        val chunk = run.toString()
        run.setLength(0)
        val text = StringBuilder()
        var i = 0
        while (i < chunk.length) {
            if (!isFormulaChar(chunk[i])) {
                text.append(chunk[i])
                i++
                continue
            }
            val end = formulaEnd(chunk, i)
            val seg = chunk.substring(i, end)
            i = end
            val braille = inlineBraille(seg, dots, provider)
            if (braille == null) {
                text.append(seg)
            } else {
                flushText(text, out, provider)
                // 公式与前后文字之间留一个空方宽的空隙，但原文已经带空格时不重复加。
                if (out.isNotEmpty() && out.last() != ' ' && out.last() != '\n') out.append(' ')
                out.append(braille)
                if (end < chunk.length && chunk[end] != ' ') out.append(' ')
            }
        }
        flushText(text, out, provider)
    }

    /** 把攒下的文字段翻成盲文；翻不出来就原样接着写。 */
    private fun flushText(text: StringBuilder, out: StringBuilder, provider: ChineseBrailleProvider?) {
        if (text.isEmpty()) return
        val chunk = text.toString()
        text.setLength(0)
        val braille = provider?.translateToUnicode(chunk)
        if (braille.isNullOrEmpty()) out.append(chunk) else out.append(braille)
    }

    /**
     * 从 [start] 起吃掉一个公式候选段，返回结束位置。
     *
     * 公式内部允许夹单个空格（`2H2 + O2 = 2H2O` 这种排版），结尾不留空格，
     * 也不跨过两个以上连续空格（那是栏间距，不是公式）。
     */
    private fun formulaEnd(text: String, start: Int): Int {
        var i = scanFormula(text, start)
        while (i < text.length) {
            var j = i
            while (j < text.length && text[j] == ' ') j++
            if (j == i || j >= text.length || j - i > 1 || !isFormulaChar(text[j])) break
            i = scanFormula(text, j)
        }
        return i
    }

    /**
     * 从 [start] 起吃掉一段公式字符。公式里可以夹汉字下标（`F浮=ρ液gV排`、`η=W有/W总`）：
     * 汉字后面紧跟公式字符时算公式内部，否则到汉字为止（`速度v很大` 里的「很大」不算公式）。
     */
    private fun scanFormula(text: String, start: Int): Int {
        var i = start
        while (i < text.length) {
            if (!isFormulaChar(text[i])) {
                val cjkEnd = cjkSubscriptEnd(text, i)
                if (cjkEnd == i) return i
                i = cjkEnd
            } else {
                i++
            }
        }
        return i
    }

    /**
     * 汉字下标段的结束位置；不算公式就返回 [start]。
     *
     * 两种算：汉字后面紧跟公式字符（`F浮=`、`ρ液g`）；或汉字正好跑到段尾、紧贴在前面的
     * 字母/数字上且不超过两个字（`…gV排` 收尾）——教材里公式常这么断句。
     */
    private fun cjkSubscriptEnd(text: String, start: Int): Int {
        if (!isCjk(text[start])) return start
        var j = start
        while (j < text.length && isCjk(text[j])) j++
        var k = j
        if (k < text.length && text[k] == ' ') k++
        if (k < text.length && isFormulaChar(text[k])) return j
        val attached = start > 0 && (text[start - 1].isDigit() || text[start - 1].isLetter())
        val shortRun = j - start <= 2
        return if (j >= text.length && attached && shortRun) j else start
    }

    private fun isCjk(ch: Char): Boolean = ch in '\u4E00'..'\u9FFF' || ch in '\u3400'..'\u4DBF'

    /** 候选段 → 点位；不像公式、太短太长、转不了，一律返回 null 交回文字线。 */
    private fun inlineBraille(seg: String, dots: Int, provider: ChineseBrailleProvider?): String? {
        val trimmed = seg.trimEnd('.', ',', ':', ';', '|', '-', '(', '/')
        if (trimmed.length !in 2..MAX_INLINE_LEN) return null
        if (!looksLikeFormula(trimmed)) return null
        return try {
            // 汉字下标（`F浮`）要靠中文翻译服务出方，与文字线用同一个提供者。
            MathBraille.encode(trimmed, dots, provider).unicode
        } catch (
            // 受理范围外的写法千奇百怪，转不了不是错误，退文字线即可；message 在
            // 这里没有可用出路（页面上不该为一个行内符号弹错），故只留返回值可辨。
            @Suppress("SwallowedException") e: IllegalArgumentException,
        ) {
            null
        }
    }

    /** 保守判定：有明确数学标记、希腊字母、上下标、分数形态，或化学式形态。 */
    private fun looksLikeFormula(seg: String): Boolean {
        if (seg.any { it in STRONG_MARKS }) return true
        if (seg.any { it in GREEK_START..GREEK_END }) return true
        if (seg.any { it in SUPERSCRIPTS }) return true
        if (FRACTION.containsMatchIn(seg)) return true
        // 化学式形态：单 token、带数字、两个以上大写字母（`H2O`、`CO2` 收，`PH`、`P12` 不收）
        return CHEM_SHAPE.matches(seg) &&
            seg.any { it in '0'..'9' } &&
            seg.count { it in 'A'..'Z' } >= 2
    }

    private fun isFormulaChar(ch: Char): Boolean = when {
        ch in '0'..'9' || ch in 'A'..'Z' || ch in 'a'..'z' -> true
        ch in STRONG_MARKS -> true
        ch in GREEK_START..GREEK_END -> true
        ch in SUPERSCRIPTS -> true
        ch in FORMULA_SIGNS -> true
        else -> false
    }
}
