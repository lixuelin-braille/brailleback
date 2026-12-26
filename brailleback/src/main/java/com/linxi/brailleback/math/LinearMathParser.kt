/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 受控线性写法 → MathML DOM 的最小解析器。
 *
 * 支持的线性子集（与 MathML 通道同一套编码规则）：
 * - 标识符字母 / 数字；已登记函数名（sin、cos、log…）按函数名识别；
 *   标识符后紧跟括号按函数调用解析（实参逗号分隔，生成等价 MathML 树）；
 * - 二元运算符 + - = < > ≤ ≥ ± × ÷ · 与逗号、小数点、百分号、度符号；
 * - 隐式乘号（`3x`、`2(3+4)`、`2sin x`）：两个因子直接相邻，不补 × 记号；
 * - 一元正负号（`-2`、`(-3)x`、`a=-b`）：允许出现在开头、运算符后、括号内；
 * - 括号 ( ) [ ] { }；根号 √ 作用于紧随的一个因子；线性别名 `sqrt`（大小写不敏感）
 *   与 √ 共用同一 msqrt 节点，支持 `sqrt(...)` 与 `sqrt x` 两种形态；
 * - 上标 ^、下标 _；分数 /。
 *
 * 不支持：分数横线以外的分式排版、矩阵、上下划线、重音、希腊字母直输、
 *   多行公式；遇到无法识别的字符直接抛 [IllegalArgumentException]。
 * 输入为 `<` 开头时走 MathML 解析，不经过本解析器。
 */

package com.linxi.brailleback.math

import org.w3c.dom.Document
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 全角 / Unicode 变体符号归一（线性与 MathML 两条通道共用）。
 *
 * 全角 ASCII（U+FF01–FF5E：数字、字母、括号、＋－＝／ 等）整段减 0xFEE0 归半角；
 * 之前只列了标点，全角**数字与字母**漏在外面，中文输入法全角模式下打出的
 * `１／２` 里的 `１２` 会原样进编码器。另收两种同形变体：∕（U+2215）、−（U+2212）。
 */
internal object MathFullwidth {
    private const val FULLWIDTH_ASCII_START = '\uFF01'
    private const val FULLWIDTH_ASCII_END = '\uFF5E'
    private const val FULLWIDTH_TO_ASCII_OFFSET = 0xFEE0

    /** 全角 ASCII 之外、中文输入法常见的同形变体。 */
    private val variants = mapOf('∕' to '/', '−' to '-')

    val replacements: Map<Char, Char> = buildMap {
        for (c in FULLWIDTH_ASCII_START..FULLWIDTH_ASCII_END) {
            put(c, c - FULLWIDTH_TO_ASCII_OFFSET)
        }
        putAll(variants)
    }

    fun normalize(text: String): String =
        buildString(text.length) {
            text.forEach { append(replacements[it] ?: it) }
        }
}

internal object LinearMathParser {

    fun parse(input: String): Element {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument()
        val tokens = tokenize(input)
        val parser = Parser(tokens, doc)
        val row = parser.parseRow()
        // 之前不看剩余记号：`(x))` 多打的右括号、`1/2)` 这类会被悄悄丢掉。
        parser.ensureConsumed()
        val math = doc.createElement("math")
        math.appendChild(row)
        return math
    }

    private sealed class Tok {
        data class Ident(val text: String) : Tok()
        /** 汉字串：物理公式里的汉字下标（`F浮`、`V排`），或单独的汉字变量名。 */
        data class Cjk(val text: String) : Tok()
        data class Number(val text: String) : Tok()
        data class Op(val text: String) : Tok()
        data class LParen(val text: String) : Tok()
        data class RParen(val text: String) : Tok()
        data class LBracket(val text: String) : Tok()
        data class RBracket(val text: String) : Tok()
        data class LBrace(val text: String) : Tok()
        data class RBrace(val text: String) : Tok()
        object Sqrt : Tok()
        object Cbrt : Tok()
        /** 四次根 `∜`：与立方根同一条 mroot 路，只是次数换成 4。 */
        object FourthRoot : Tok()
        object Caret : Tok()
        object Underscore : Tok()
        object Slash : Tok()
    }

    /**
     * 切一段标识符。标志符开头如果是已登记的函数名（sin、cos、arcsin…），先把它单独
     * 切出来：`sinA` 是两个记号 sin / A，读作函数符 + 字母，而不是 s i n A 逐个字母。
     * 只切「函数名 + 后面还有字母」的形态，单独一个 `sin` 也照常切出，等价不变。
     */
    private fun identAt(text: String, start: Int): IdentHead {
        var j = start
        // 汉字不并进字母串：`F浮` 是 F + 汉字下标，交给 parseScript 组 msub。
        while (j < text.length && text[j].isLetter() && !isCjk(text[j])) j++
        val run = text.substring(start, j)
        val fn = MathTables.functions.keys
            .filter { run.length > it.length && run.startsWith(it) }
            .maxByOrNull { it.length }
        return if (fn == null) IdentHead(run, j) else IdentHead(fn, start + fn.length)
    }

    private data class IdentHead(val text: String, val end: Int)

    /** 中文输入法常把半角符号转成全角/Unicode 变体；先归一到线性子集识别的字符。 */
    private fun normalize(input: String): String = MathFullwidth.normalize(input)

    private fun tokenize(input: String): List<Tok> {
        val out = mutableListOf<Tok>()
        val text = normalize(input)
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            i = when {
                ch.isWhitespace() -> i + 1
                isCjk(ch) -> {
                    var j = i
                    while (j < text.length && isCjk(text[j])) j++
                    out.add(Tok.Cjk(text.substring(i, j)))
                    j
                }
                ch.isLetter() -> {
                    val head = identAt(text, i)
                    out.add(Tok.Ident(head.text))
                    head.end
                }
                ch.isDigit() -> {
                    val end = numberEnd(text, i)
                    out.add(Tok.Number(text.substring(i, end)))
                    end
                }
                else -> {
                    out.add(singleCharToken(ch))
                    i + 1
                }
            }
        }
        return out
    }

    /** 汉字（含扩展 A 区）：初中物理公式里的汉字下标（`F浮`、`V排`、`W有`）。 */
    private fun isCjk(ch: Char): Boolean = ch in '\u4E00'..'\u9FFF' || ch in '\u3400'..'\u4DBF'

    /**
     * 一个数到哪儿结束。整数之外还吃一段小数：`1.5`、`0.25` 要当一个数整体交给编码器
     * （数字内部小数点、不再补发数字号）。以前小数点被当成二元运算符，读成「1 . 5」。
     */
    private fun numberEnd(text: String, start: Int): Int {
        var j = start
        while (j < text.length && text[j].isDigit()) j++
        val hasFraction = j + 1 < text.length && text[j] == '.' && text[j + 1].isDigit()
        if (!hasFraction) return j
        j++
        while (j < text.length && text[j].isDigit()) j++
        return j
    }

    /** 单字符记号；不在子集里的字符直接报可读原因。 */
    private fun singleCharToken(ch: Char): Tok = when (ch) {
        '√' -> Tok.Sqrt
        '∛' -> Tok.Cbrt
        '∜' -> Tok.FourthRoot
        '^' -> Tok.Caret
        '_' -> Tok.Underscore
        '/' -> Tok.Slash
        '(' -> Tok.LParen("(")
        ')' -> Tok.RParen(")")
        '[' -> Tok.LBracket("[")
        ']' -> Tok.RBracket("]")
        '{' -> Tok.LBrace("{")
        '}' -> Tok.RBrace("}")
        in LINEAR_OPERATORS -> Tok.Op(ch.toString())
        else -> throw IllegalArgumentException("线性写法含无法识别的字符：'$ch'")
    }

    /**
     * 线性写法里的运算符字符集。
     *
     * 前一段是四则/关系/单位符号；后一段是初中几何、代数必用的几个单字符号，
     * 它们本来就在符号表里，只是夹在算式里时被当成「无法识别的字符」挡住了：
     * 比号 `:` `∶`、圆心 `⊙`、角 `∠`、垂直 `⊥`、平行 `∥`、三角形 `△`、因为所以
     * `∵∴`、全等相似 `≅∽≌`、约等不等 `≈≠`、集合 `∪∩∈`、无穷 `∞`、箭头 `→⇌`、
     * 气体/沉淀 `↑↓`、教材乘点 `⋅`（别名把 `·` 换成它）、绝对值竖线 `|`。
     * 表里没有的仍然不列，照旧报无表项。`⌒` 弧原先在这里，2026-12-13 已补进表（见下）。
     *
     * 2026-12-13 补：集合与逻辑一组（∉ ⊂ ⊆ ∅ ∀ ∃）、推演与等价（⇒ ⇔ ≡ ∝）、
     * 千分号 ‰、连乘 ∏、积分 ∫ —— 这些在表里都有点位，只是入口原先不认字符，
     * 一到高中集合/不等式/微积分就整串失败。这里只放行，点位一律照表。
     *
     * 上划线（平均数 `x̄`）：组合用上划线 U+0304 与独立上划线 U+00AF 都收，作为
     * 后置符号把前一个因子包成 `<mover>`（读音「x 上划线」）。
     *
     * 2026-12-13 补省略号：`…`(U+2026) 与 `⋯`(U+22EF) 都放行，出 ⠐⠐⠐。
     * 点位出处是参考实现 Brailix cn_current 实跑结果——`17÷5=3……2` 出
     * `⠼⠁⠛⠲⠼⠑⠶⠼⠉⠐⠐⠐⠐⠐⠐⠀⠼⠃`、`a1+a2+…+an` 出 `⠐⠐⠐`，
     * 即一个省略号三个 ⠐。小学除法「商…余」与初中数列都靠它。
     *
     * 2026-12-13 补弧号 `⌒`(U+2312)：出 ⠫⠥（indicator.symbol ⠫ + ⠥），
     * 几何「弦AB所对的弧」要用。点位出处是彗光「数学」通道实跑——单独 `⌒` 出
     * `⠀⠀⠫⠥`、`⌒AB` 出 `⠀⠀⠫⠥⠠⠠⠁⠃`；同批 `⌓` `⍟` `⌁` `😀` 全部出空，
     * 因此可排除「未知字符兜底」，是真表项。角色按 shape，可作前缀标记
     * 贴在后面的字母上（与 ∠ ⊙ 同一路）。
     *
     * 仍未入表的：`⇄` `⇂` `⋮` `♭/♯/♮` —— 彗光实跑同样出空，无出处，不造点位。
     */
    private val LINEAR_OPERATORS: Set<Char> = (
        "+-=<>≤≥±×÷·⋅.,°′%‰" +
            ":∶⊙∠⊥∥△∵∴≅∽≌≈≠∪∩∈∉⊂⊆∅∞→⇌⇒⇔↑↓|≡∝∀∃∏∫□○" +
            "\u2026\u22EF\u2312" +
            "\u0304\u00AF;"
        ).toSet()

    /**
     * 自己就能站住、后面不必再跟操作数的符号：`∞`、空集 `∅`，以及省略号 `…`/`⋯`。
     * `A=∅`、`x→+∞`、`a₁+a₂+…`、`3……2` 都在这一条上。
     */
    private val STANDALONE_SYMBOLS = setOf("∞", "∅", "\u2026", "\u22EF")

    /**
     * 只能当前缀用的符号：正负号 `±`、因为所以 `∵∴`、任意存在 `∀∃`、
     * 连乘 `∏`、积分 `∫`。它们前面没有左操作数（`±3`、`∵a=b`、`∀x`、`∏a_i`），
     * 按二元运算符处理会报「前后缺少操作数」。
     */
    private val PREFIX_SYMBOLS = setOf("±", "∵", "∴", "∀", "∃", "∏", "∫")
    /**
     * 可以悬空收尾的后置符号：`45°`、`30′`、`25%`、`CO2↑`、`|x|` 结尾的竖线，
     * 后面不需要再跟操作数。`20′′`（秒）是两个后置符号连着写，也允许。
     * 省略号 `…`/`⋯` 同理：`a₁+a₂+…` 收尾不报错，`3……2` 两个挨着写也放过。
     */
    private val POSTFIX_OPS = setOf("°", "′", "%", "‰", "↑", "↓", "|", "\u2026", "\u22EF")

    private class Parser(private val tokens: List<Tok>, private val doc: Document) {
        private var pos = 0

        /** 括号/因子嵌套深度（05-12：防 StackOverflow，超阈值抛可读错误）。 */
        private var depth = 0

        private fun peek(): Tok? = tokens.getOrNull(pos)
        private fun next(): Tok = tokens[pos++]

        fun parseRow(): Element = parseRow(stopOnComma = false)

        /** 整条表达式读完后再有剩余记号，就是多打了东西，不能悄悄丢掉。 */
        fun ensureConsumed() {
            val left = peek() ?: return
            throw IllegalArgumentException("公式到这里已经完整，后面多出了${describe(left)}")
        }

        /**
         * 解析一行表达式；[stopOnComma] 为 true 时在逗号处断停（函数实参列表用），
         * 逗号留给上层实参循环消费，不包进当前表达式的 mrow。
         *
         * 相邻两个因子之间是隐式乘号（`3x`、`2(3+4)`、`2sin x`）：不补 × 记号，
         * 直接接成并排的两个子节点，与手写 MathML 的 `<mn>3</mn><mi>x</mi>` 同义。
         */
        private fun parseRow(stopOnComma: Boolean): Element {
            val children = mutableListOf<Element>()
            children.add(parseTerm())
            while (appendNext(children, stopOnComma)) {
                // 单元由 appendNext 自己追加；这里只关心还有没有下一个。
            }
            if (children.size == 1) return children.first()
            val row = doc.createElement("mrow")
            children.forEach { row.appendChild(it) }
            return row
        }

        /**
         * 往当前行追加一个单元；返回 false 表示这一行到此为止（行尾、逗号断点、
         * 或悬空单位符号后面已经没有操作数）。
         */
        private fun appendNext(children: MutableList<Element>, stopOnComma: Boolean): Boolean {
            val t = peek() ?: return false
            if (t is Tok.Op && stopOnComma && t.text == ",") return false
            // 分号只在大括号里当行分隔（方程组/不等式组），这里遇到就交回调用方。
            if (t is Tok.Op && t.text == ";") return false
            if (t is Tok.Op) return appendOperator(children, t)
            if (!startsFactor(t)) return false
            children.add(parseTerm())
            return true
        }

        /**
         * 追加一个运算符及其右操作数。后置符号（° ′ % ↑ ↓ |）可以没有右操作数：
         * `45°`、`25%`、`|x|` 说到这儿就完了；`20′′`（秒）是两个后置符号连着写，
         * 也照此放过。
         */
        private fun appendOperator(children: MutableList<Element>, t: Tok.Op): Boolean {
            next()
            if (t.text == "\u0304" || t.text == "\u00AF") {
                val base = children.removeLastOrNull()
                    ?: throw IllegalArgumentException("上划线前面缺少底数（平均数写成 x̄）")
                val mark = doc.createElement("mo")
                // 统一用 U+00AF 的 bar 表项，编码器按「上划线 + 单横」出方。
                mark.textContent = "\u00AF"
                val over = doc.createElement("mover")
                over.appendChild(base)
                over.appendChild(mark)
                children.add(over)
                return true
            }
            val mo = doc.createElement("mo")
            mo.textContent = t.text
            children.add(mo)
            if (t.text in POSTFIX_OPS) {
                val after = peek()
                if (after == null) return false
                // 后置符号后面是另一个运算符（`|x|=5`、`20′′`、`45°` 后接 `+`）时，
                // 说明这里已经说完了：不再向下要操作数，交给下一轮把运算符接上。
                if (after is Tok.Op) return true
            }
            children.add(parseTerm())
            return true
        }

        /** 分数 `/` 比加减号结合更紧：`1/2+3` 是 (1/2)+3，`a/b/c` 左结合。 */
        private fun parseTerm(): Element {
            var left = parseUnary()
            while (peek() is Tok.Slash) {
                next()
                val frac = doc.createElement("mfrac")
                frac.appendChild(left)
                frac.appendChild(parseUnary())
                left = frac
            }
            return left
        }

        /**
         * 一元正负号：开头 `-2`、运算符后 `a=-b`、括号内 `(-3)x` 都走这里。
         * 负号仍出 `<mo>-</mo>`（编码器把它归一成 U+2212 的减号点位），
         * 一元的语义差别只体现在「前面没有操作数、因此不补空方」。
         */
        private fun parseUnary(): Element {
            val t = peek()
            // 无穷、空集是独立常量，后面不带操作数：区间 `(1,+∞)`、`A=∅` 都靠这条。
            if (t is Tok.Op && t.text in STANDALONE_SYMBOLS) {
                next()
                return leaf("mo", t.text)
            }
            // 前缀符号：`±3`、`∵a=b`、`∀x`、`∏a_i`、`∫f(x)`。贴在后面那个因子上，
            // 不补前空方（编码器按「行首运算符」处理）。
            if (t is Tok.Op && t.text in PREFIX_SYMBOLS) {
                next()
                val mo = doc.createElement("mo")
                mo.textContent = t.text
                val row = doc.createElement("mrow")
                row.appendChild(mo)
                row.appendChild(parseUnary())
                return row
            }
            if (t is Tok.Op && (t.text == "-" || t.text == "+")) {
                next()
                val mo = doc.createElement("mo")
                mo.textContent = t.text
                val row = doc.createElement("mrow")
                row.appendChild(mo)
                row.appendChild(parseUnary())
                return row
            }
            return parseScript()
        }

        /** 这个记号能不能起一个因子（隐式乘号的判定依据）。 */
        private fun startsFactor(t: Tok?): Boolean = when (t) {
            is Tok.Number, is Tok.Ident, is Tok.Cjk, is Tok.LParen, is Tok.LBracket,
            is Tok.LBrace, Tok.Sqrt, Tok.Cbrt, Tok.FourthRoot -> true
            else -> false
        }

        /** 形状类符号（role=shape）：可以出现在因子位当前缀标记，不需要左操作数。 */
        private fun isShapeSymbol(text: String): Boolean =
            text.length == 1 && MathTables.symbols[text[0]]?.role == "shape"

        private fun parseScript(): Element {
            var base = parseFactor()
            base = parseCjkSubscript(base)
            while (peek() is Tok.Caret || peek() is Tok.Underscore) {
                val kind = next()
                // 指数可以是负数或带符号（`10^-3`、`10⁻³` 展开后就是这种形态），
                // 所以按一元表达式解析，不能只认单个因子。
                val child = parseUnary()
                val tag = if (kind is Tok.Caret) "msup" else "msub"
                val node = doc.createElement(tag)
                node.appendChild(base)
                node.appendChild(child)
                base = node
            }
            return base
        }

        /**
         * 汉字紧跟在因子上就是汉字下标：`F浮` 读作 F 下标 浮，`V排`、`W有` 同理。
         * 连续的汉字算一个下标（`F浮力`）；不再出现汉字就原样返回。
         */
        private fun parseCjkSubscript(head: Element): Element {
            var base = head
            while (true) {
                val t = peek() as? Tok.Cjk ?: return base
                next()
                val node = doc.createElement("msub")
                node.appendChild(base)
                node.appendChild(leaf("mi", t.text))
                base = node
            }
        }

        private fun parseFactor(): Element {
            depth++
            require(depth <= MAX_DEPTH) { "公式嵌套过深（超过 $MAX_DEPTH 层），已中止" }
            return try {
                when (val t = peek()) {
            is Tok.LParen -> {
                next()
                val inner = parseRow()
                // 区间写法允许右端是方括号：`(1,2]`。
                val close = if (peek() is Tok.RBracket) "]" else ")"
                expectClose(close)
                fenced("(", close, inner)
            }
            is Tok.LBracket -> {
                next()
                bracketGroup()
            }
            is Tok.LBrace -> {
                next()
                braceGroup()
            }
            is Tok.Sqrt -> {
                next()
                val root = doc.createElement("msqrt")
                root.appendChild(parseFactor())
                root
            }
            // 立方根：`∛8` 与手写 `<mroot>8 3</mroot>` 同一条路（八年级「立方根」必用）。
            is Tok.Cbrt -> {
                next()
                val root = doc.createElement("mroot")
                root.appendChild(parseFactor())
                root.appendChild(leaf("mn", "3"))
                root
            }
            // 四次根 `∜16`：同样一条 mroot，次数 4，不另造点位。
            is Tok.FourthRoot -> {
                next()
                val root = doc.createElement("mroot")
                root.appendChild(parseFactor())
                root.appendChild(leaf("mn", "4"))
                root
            }
            is Tok.Number -> {
                next()
                leaf("mn", t.text)
            }
            // 单独的汉字（`浮力`）当成一个汉字变量名交给编码器，由中文翻译服务出方。
            is Tok.Cjk -> {
                next()
                leaf("mi", t.text)
            }
            is Tok.Ident -> {
                next()
                when {
                    t.text.equals("sqrt", ignoreCase = true) -> parseSqrt()
                    peek() is Tok.LParen -> parseFunctionCall(t.text)
                    // 已登记函数名走 mi 函数路径；未登记的多字母词也进 mi，由编码器逐字母回退。
                    else -> leaf("mi", t.text)
                }
            }
            // 形状类符号（⊙ 圆心、∠ 角、△ 三角）是「前缀标记」：`⊙O`、`∠A` 里它前面
            // 没有左操作数，按二元运算符处理会报「前后缺少操作数」。垂直竖线 `|` 同理
            // 按前缀开绝对值（`|x|` 的收尾由 appendNext 的后置放行处理）。
            is Tok.Op -> {
                if (!isShapeSymbol(t.text) && t.text != "|") throw IllegalArgumentException(unexpectedFactor(t))
                next()
                val mo = doc.createElement("mo")
                mo.textContent = t.text
                val row = doc.createElement("mrow")
                row.appendChild(mo)
                // 绝对值里可以直接是负数（`|-5|`），所以这里按一元表达式解析，
                // 形状类符号（⊙O、∠A）也走同一条路，行为不变。
                row.appendChild(parseUnary())
                row
            }
            // 说人话：读屏用户听到「Op(text=-)」无从判断怎么改。
            else -> throw IllegalArgumentException(unexpectedFactor(t))
                }
            } finally {
                depth--
            }
        }

        /**
         * 方括号。里面没有分号就是普通方括号（`[x+1]`），右端可以是圆括号（区间 `[1,2)`）；
         * 有分号就是矩阵 `[1,2;3,4]`，分号分行、逗号分列，交给编码器的矩阵通道。
         * 用方括号是因为圆括号的 `(1,2)` 在教材里是坐标/区间，语义不唯一。
         */
        private fun bracketGroup(): Element {
            if (!hasRowSeparator()) {
                val inner = parseRow()
                val close = if (peek() is Tok.RParen) ")" else "]"
                expectClose(close)
                return fenced("[", close, inner)
            }
            val table = doc.createElement("mtable")
            var more = true
            while (more) {
                table.appendChild(matrixRow())
                more = peek() is Tok.Op && (peek() as Tok.Op).text == ";"
                if (more) next()
            }
            expectClose("]")
            val group = doc.createElement("mrow")
            group.appendChild(leaf("mo", "["))
            group.appendChild(table)
            group.appendChild(leaf("mo", "]"))
            return group
        }

        /** 矩阵的一行：逗号分列，每列一个 `<mtd>`。 */
        private fun matrixRow(): Element {
            val row = doc.createElement("mtr")
            var more = true
            while (more) {
                val cell = doc.createElement("mtd")
                cell.appendChild(parseRow(stopOnComma = true))
                row.appendChild(cell)
                more = peek() is Tok.Op && (peek() as Tok.Op).text == ","
                if (more) next()
            }
            return row
        }

        /**
         * 大括号。里面没有分号就是一个普通分组（`{a+b}`）；有分号就是方程组 / 不等式组，
         * 每行一个 `<mtr>`，交给编码器既有的 cases 行前缀（⠎ 首行、⠇ 中间、⠣ 末行）。
         * 线性写法：`{x+y=5; x-y=1}`、`{x>1; x<3}`。
         */
        private fun braceGroup(): Element {
            if (!hasRowSeparator()) {
                val inner = parseRow()
                expectClose("}")
                return fenced("{", "}", inner)
            }
            val table = doc.createElement("mtable")
            var more = true
            while (more) {
                val row = doc.createElement("mtr")
                val cell = doc.createElement("mtd")
                cell.appendChild(parseRow())
                row.appendChild(cell)
                table.appendChild(row)
                val t = peek()
                more = t is Tok.Op && t.text == ";"
                if (more) next()
            }
            expectClose("}")
            val group = doc.createElement("mrow")
            val open = doc.createElement("mo")
            open.textContent = "{"
            group.appendChild(open)
            group.appendChild(table)
            return group
        }

        /** 当前括号层里有没有分号行分隔（嵌套括号里的分号不算）。 */
        private fun hasRowSeparator(): Boolean {
            var depth = 0
            for (k in pos until tokens.size) {
                when (val t = tokens[k]) {
                    is Tok.LParen, is Tok.LBracket, is Tok.LBrace -> depth++
                    is Tok.RBrace -> {
                        if (depth == 0) return false
                        depth--
                    }
                    is Tok.RParen, is Tok.RBracket -> depth--
                    is Tok.Op -> if (t.text == ";" && depth == 0) return true
                    else -> Unit
                }
            }
            return false
        }

        /**
         * 此处本该是数字、字母、括号或根号，却遇到了别的（或什么都没有）。
         * 常见于连续两个运算符（`1+-`）、`=` 后面直接结束、括号没配对。
         */        private fun unexpectedFactor(t: Tok?): String {
            if (t == null) return "公式不完整：结尾缺少数字或字母"
            if (t is Tok.Op) return "运算符“${t.text}”前后缺少操作数"
            return "此处不该出现${describe(t)}，请检查是否多打了符号或括号没配对"
        }

        /** 记号的人话名称，用于错误播报。 */
        private fun describe(t: Tok): String = when (t) {
            is Tok.Op -> "运算符“${t.text}”"
            is Tok.LParen -> "左括号“(”"
            is Tok.RParen -> "右括号“)”"
            is Tok.LBracket -> "左方括号“[”"
            is Tok.RBracket -> "右方括号“]”"
            is Tok.LBrace -> "左花括号“{”"
            is Tok.RBrace -> "右花括号“}”"
            is Tok.Ident -> "字母“${t.text}”"
            is Tok.Cjk -> "汉字“${t.text}”"
            is Tok.Number -> "数字“${t.text}”"
            Tok.Sqrt -> "根号"
            Tok.Cbrt -> "立方根号"
            Tok.FourthRoot -> "四次根号"
            Tok.Caret -> "上标符号“^”"
            Tok.Underscore -> "下标符号“_”"
            Tok.Slash -> "除号“/”"
        }

        /**
         * `sqrt` 线性别名（大小写不敏感），与 `√`/`<msqrt>` 共用同一根号节点。
         * 支持 `sqrt(...)` 与 `sqrt x` 两种形态；括号只作分组：包单个原子因子时
         * 不保留界符，包复合表达式（含运算符）时保留括号，对齐 Brailix 根号口径。
         */
        private fun parseSqrt(): Element {
            val body: Element = if (peek() is Tok.LParen) {
                next()
                val inner = parseRow()
                expectClose(")")
                if (isAtomicFactor(inner)) inner else fenced("(", ")", inner)
            } else {
                parseFactor()
            }
            val root = doc.createElement("msqrt")
            root.appendChild(body)
            return root
        }

        /** 标识符后紧跟括号：按函数调用解析，实参逗号分隔，生成等价 MathML 树。 */
        private fun parseFunctionCall(name: String): Element {
            next() // 消费 LParen
            if (peek() is Tok.RParen) {
                throw IllegalArgumentException("函数调用 '$name' 实参为空")
            }
            val args = mutableListOf<Element>()
            args.add(parseRow(stopOnComma = true))
            while (peek() is Tok.Op && (peek() as Tok.Op).text == ",") {
                next()
                if (peek() is Tok.RParen) {
                    throw IllegalArgumentException("函数调用 '$name' 逗号后缺实参")
                }
                args.add(parseRow(stopOnComma = true))
            }
            expectClose(")")
            val call = doc.createElement("mrow")
            call.appendChild(leaf("mi", name))
            val fenced = doc.createElement("mfenced")
            args.forEach { fenced.appendChild(it) }
            call.appendChild(fenced)
            return call
        }

        /** 分组括号可省略的原子因子：单个数字 / 字母 / 上下标 / 根号 / 已围栏表达式。 */
        private fun isAtomicFactor(el: Element): Boolean {
            val tag = el.tagName.substringAfter(':').lowercase()
            return tag in setOf(
                "mn", "mi", "msub", "msup", "msubsup", "mroot", "msqrt", "mfenced",
            )
        }

        private fun fenced(open: String, close: String, inner: Element): Element {
            val node = doc.createElement("mfenced")
            node.setAttribute("open", open)
            node.setAttribute("close", close)
            node.appendChild(inner)
            return node
        }

        private fun leaf(tag: String, text: String): Element {
            val el = doc.createElement(tag)
            el.textContent = text
            return el
        }

        private fun expectClose(char: String) {
            val tok = peek()
            val match = when (char) {
                ")" -> tok is Tok.RParen
                "]" -> tok is Tok.RBracket
                "}" -> tok is Tok.RBrace
                else -> false
            }
            if (!match) throw IllegalArgumentException("括号不匹配，期望 '$char'，实际 $tok")
            next()
        }

        private companion object {
            const val MAX_DEPTH = 200
        }
    }
}
