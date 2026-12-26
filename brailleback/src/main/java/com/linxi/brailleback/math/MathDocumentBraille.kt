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

    /** 行内公式候选段长度上限：超长段按运算符再切分子段试，不再一刀切回汉字线。 */
    private const val MAX_INLINE_LEN = 120

    /** 切分子段用的强运算符（不切括号内层级，行内公式口径够用）。 */
    private val SPLIT_OPERATORS = setOf('=', '+', '−', '-', '/', '|', ';', ',', '·', '×', '÷', '≤', '≥', '≠', '≈', '→')

    /** 明确的数学标记，命中其一才考虑走公式通道。宁可少转，不可乱转。 */
    private const val STRONG_MARKS = "=<>+^_−×÷·±°℃%√∛≤≥≠≈∞→←⇌↑↓∠⊥∥△≌∽∪∩∈∑∫"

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

    /** 未译样本截取长度：只留开头一点定位用，不把整段塞进播报。 */
    private const val SAMPLE_LEN = 12

    /** 文档转换报告：盲文流、未译出的候选段计数与首个失败样本。 */
    data class Report(
        val text: String,
        val failedCount: Int,
        val failedSample: String?,
    )

    /**
     * 整篇文档转盲文（只取盲文流，与既有调用方口径一致）。
     *
     * @param text 抽取后的纯文本（可含已是 U+2800–U+28FF 的盲文点位）
     * @param provider 汉字翻译提供者；null 或翻译结果为空时该段原样保留
     * @param dotsPerCell 6 或 8，交给 [MathBraille]
     */
    fun encode(text: String, provider: ChineseBrailleProvider?, dotsPerCell: Int = 6): String =
        encodeWithReport(text, provider, dotsPerCell).text

    /**
     * 整篇文档转盲文并记录未译样本（05-04：失败可定位）。
     * 既有 [encode] 签名不变，新增报告字段默认空，调用方兼容。
     */
    fun encodeWithReport(
        text: String,
        provider: ChineseBrailleProvider?,
        dotsPerCell: Int = 6,
    ): Report {
        if (text.isEmpty()) return Report("", 0, null)
        val out = StringBuilder(text.length)
        val run = StringBuilder()
        var failedCount = 0
        var failedSample: String? = null
        for (ch in text) {
            when {
                ch == '\n' -> {
                    val r = emitMixed(run, out, provider, dotsPerCell)
                    failedCount += r.first
                    failedSample = failedSample ?: r.second
                    out.append('\n')
                }
                ch.code in BRAILLE_START..BRAILLE_END -> {
                    val r = emitMixed(run, out, provider, dotsPerCell)
                    failedCount += r.first
                    failedSample = failedSample ?: r.second
                    out.append(ch)
                }
                else -> run.append(ch)
            }
        }
        val r = emitMixed(run, out, provider, dotsPerCell)
        failedCount += r.first
        failedSample = failedSample ?: r.second
        return Report(out.toString(), failedCount, failedSample)
    }

    /**
     * 一段连续普通文字：切成文字段与公式候选段，分别出方。
     * @return 本段未译候选段数、首个失败样本（可空）。
     */
    private fun emitMixed(
        run: StringBuilder,
        out: StringBuilder,
        provider: ChineseBrailleProvider?,
        dots: Int,
    ): Pair<Int, String?> {
        if (run.isEmpty()) return 0 to null
        val chunk = run.toString()
        run.setLength(0)
        val text = StringBuilder()
        var failed = 0
        var sample: String? = null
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
                failed++
                sample = sample ?: sampleOf(seg)
            } else {
                flushText(text, out, provider)
                // 公式与前后文字之间留一个空方宽的空隙，但原文已经带空格时不重复加。
                if (out.isNotEmpty() && out.last() != ' ' && out.last() != '\n') out.append(' ')
                out.append(braille)
                if (end < chunk.length && chunk[end] != ' ') out.append(' ')
            }
        }
        flushText(text, out, provider)
        return failed to sample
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

    /** 候选段 → 点位；不像公式、太短、转不了，一律返回 null 交回文字线。 */
    private fun inlineBraille(seg: String, dots: Int, provider: ChineseBrailleProvider?): String? {
        val trimmed = seg.trimEnd('.', ',', ':', ';', '|', '-', '(', '/')
        if (trimmed.length !in 2..MAX_INLINE_LEN) return null
        if (!looksLikeFormula(trimmed)) return null
        encodeWhole(trimmed, dots, provider)?.let { return it }
        // 超长复合公式：整段转不了时按强运算符切子段，各段都能成才拼起来；
        // 有一段不成则整段退回文字线，不丢成分。
        return splitAndEncode(trimmed, dots, provider)
    }

    /** 整段直编；失败返回 null（不抛到界面层）。 */
    private fun encodeWhole(seg: String, dots: Int, provider: ChineseBrailleProvider?): String? = try {
        // 汉字下标（`F浮`）要靠中文翻译服务出方，与文字线用同一个提供者。
        MathBraille.encode(seg, dots, provider).unicode
    } catch (
        @Suppress("SwallowedException") e: IllegalArgumentException,
    ) {
        null
    }

    /** 按强运算符切分子段；全部子段编码成功才拼接，否则 null。 */
    private fun splitAndEncode(seg: String, dots: Int, provider: ChineseBrailleProvider?): String? {
        val pieces = splitOnOperators(seg)
        if (pieces.size <= 1) return null
        val encoded = pieces.map { piece ->
            val trimmed = piece.trim()
            if (trimmed.isEmpty() || !looksLikeFormula(trimmed)) return null
            encodeWhole(trimmed, dots, provider) ?: return null
        }
        return encoded.joinToString(" ")
    }

    /** 顶层按强运算符切开；括号内的运算符不切（行内公式口径，不做完整层级栈）。 */
    private fun splitOnOperators(seg: String): List<String> {
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        var depth = 0
        for (ch in seg) {
            when (ch) {
                '(', '[', '{' -> depth++
                ')', ']', '}' -> depth = maxOf(0, depth - 1)
                in SPLIT_OPERATORS -> if (depth == 0) {
                    parts.add(current.toString())
                    current.setLength(0)
                    continue
                }
            }
            current.append(ch)
        }
        parts.add(current.toString())
        return parts
    }

    /** 失败样本：截开头少量字符，去掉首尾空白，便于定位是哪一段没译出来。 */
    private fun sampleOf(seg: String): String? =
        seg.trim().take(SAMPLE_LEN).ifEmpty { null }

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
