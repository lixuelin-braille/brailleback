/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 化学式 / 化学方程式的最小识别与结构解析（纯 JVM，不依赖 Android）。
 *
 * 为什么要单独一条通道：化学盲文不是数学盲文的特例——下标不带上标符号（用 Antoine
 * 低位数字）、元素大小写另有规则（化学式指示符 ⠸ 与大写号 ⠠ 的分工）、电荷用
 * 46 前缀的 ⠨、气体/沉淀箭头紧贴、括号与结晶水有固定写法。把这些硬塞进数学通道，
 * 读者读到的是「H 下标 2 S O 下标 4」，不是化学式。
 *
 * 支持子集（初中常见，按需扩）：
 * - 元素符号（118 个元素表，区分 1/2 字母）、阿拉伯数字下标；
 * - 括号 ( ) [ ]，括号后可跟下标与电荷；
 * - 电荷：`Na+`、`Cl-`、`Mg2+`、`SO42-`、`^2+` 三种写法；
 * - 反应连接符：`+`、`=`、`->`、`→`、`⇌`、`←`、`<-`；
 * - 气体/沉淀箭头 ↑ ↓（紧贴）、结晶水 `.`（`CuSO4.5H2O`）、三键 `#`、双键 `==`；
 * - 物理状态标注 (s) (l) (g) (aq)、条件里的加热符 Δ / △。
 *
 * 识别原则（宁可退回数学通道，也不硬认）：整串必须完整符合上面子集，且至少出现
 * 一处化学特征（下标数字、电荷、键、箭头、结晶水、状态、加热符）。这样 `P=UI`、
 * `v=s/t` 这类物理式子和 `x2+y2` 之类代数式不会误判成化学式。
 *
 * 不做：反应条件（`=MnO2=`、`=Δ=` 夹在连接符中间）、结构式（键线式）、
 * 离子方程式配平、同位素左上标、有机物缩写。
 */

package com.linxi.brailleback.math

/** 不满足化学式子集：调用方据此退回数学通道，不做任何提示。 */
internal class NotChemFormulaException(message: String) : IllegalArgumentException(message)

/** 118 个元素符号（IUPAC），用于校验「这串字母到底是不是元素」。 */
internal object ChemElements {
    private val symbols: Set<String> = (
        "H He Li Be B C N O F Ne Na Mg Al Si P S Cl Ar K Ca Sc Ti V Cr Mn Fe Co Ni Cu Zn " +
            "Ga Ge As Se Br Kr Rb Sr Y Zr Nb Mo Tc Ru Rh Pd Ag Cd In Sn Sb Te I Xe Cs Ba La Ce " +
            "Pr Nd Pm Sm Eu Gd Tb Dy Ho Er Tm Yb Lu Hf Ta W Re Os Ir Pt Au Hg Tl Pb Bi Po At Rn " +
            "Fr Ra Ac Th Pa U Np Pu Am Cm Bk Cf Es Fm Md No Lr Rf Db Sg Bh Hs Mt Ds Rg Cn Nh Fl " +
            "Mc Lv Ts Og"
        ).split(" ").toSet()

    fun isElement(symbol: String): Boolean = symbol in symbols
}

/** 化学式里的一个键：教材写 `#` 表三键、`==` 表双键。 */
internal enum class ChemBond { DOUBLE, TRIPLE }

/** 离子电荷：magnitude 为 1 时不读数字，只读符号。 */
internal data class ChemCharge(val magnitude: Int, val positive: Boolean)

/** 化学式里的一个构件。 */
internal sealed interface ChemPiece {
    /** 元素符号 + 可选下标 + 可选电荷（`Na+`、`SO42-` 里的 S/O 各算一个）。 */
    data class Element(val symbol: String, val count: String?, val charge: ChemCharge?) : ChemPiece

    /** 括号组：`Ca(OH)2` 的 `(OH)2`。 */
    data class Group(
        val open: Char,
        val close: Char,
        val inner: List<ChemPiece>,
        val count: String?,
        val charge: ChemCharge?,
    ) : ChemPiece

    /** 结构键（紧贴两侧原子）。 */
    data class Bond(val kind: ChemBond) : ChemPiece

    /** 结晶水点 `.`，后面可跟系数（`CuSO4.5H2O` 的 `.5`）。 */
    data class Hydrate(val coefficient: String?) : ChemPiece

    /** 紧贴的气体 ↑ / 沉淀 ↓ 箭头。 */
    data class GasArrow(val arrow: Char) : ChemPiece

    /** 物理状态标注 (s)(l)(g)(aq)。 */
    data class StateLabel(val text: String) : ChemPiece

    /** 加热条件符 Δ / △。 */
    data object Heat : ChemPiece
}

/** 方程式里的一项：一个物种（可带系数），或一个连接符。 */
internal sealed interface ChemUnit {
    data class Species(val coefficient: String?, val pieces: List<ChemPiece>) : ChemUnit

    data class Connector(val text: String) : ChemUnit
}

/** 识别结果：解析成功的式子才返回；不满足子集一律 null。 */
internal object ChemFormula {

    /** 解析整串化学式；不是化学式时返回 null（调用方继续走数学通道）。 */
    @Suppress("SwallowedException") // 「不是化学式」正是返回 null 的语义：异常内容不写日志、不弹给用户
    fun parseOrNull(input: String): List<ChemUnit>? {
        val raw = input.trim()
        if (raw.isEmpty() || raw.length > MAX_LENGTH) return null
        val text = foldScriptDigits(raw)
        val parser = ChemParser(text)
        return try {
            val units = parser.parse()
            // 只有「化学特征」还不够：`1.5` 会被读成「系数 1 + 结晶水 .5」，一个元素
            // 都没有。必须至少出现一个元素符号才算化学式，否则退回数学通道。
            if (parser.triggers.isEmpty() || !hasElement(units)) null else units
        } catch (e: NotChemFormulaException) {
            null
        }
    }

    /** 整串里有没有元素符号（括号组要递归看）。 */
    private fun hasElement(units: List<ChemUnit>): Boolean =
        units.any { unit -> unit is ChemUnit.Species && unit.pieces.any { hasElement(it) } }

    private fun hasElement(piece: ChemPiece): Boolean = when (piece) {
        is ChemPiece.Element -> true
        is ChemPiece.Group -> piece.inner.any { hasElement(it) }
        else -> false
    }

    /**
     * 把 Unicode 上下标数字与电荷号折成普通字符：`H₂O` → `H2O`、`Ca²⁺` → `Ca2+`、
     * `SO₄²⁻` → `SO42-`。
     *
     * 从 Word / 网页 / 教辅复制出来的化学式几乎都是这种单字符上下标，而化学通道的
     * 下标与电荷本来是靠「数字紧跟 +/-」的规则分出来的，折成普通字符后规则原样适用：
     * `SO42-` 就是「下标 4、电荷 2−」。折在这里而不是入口，是因为数学通道里
     * `x₁` 必须保留下标语义，不能被折成 `x1`（那会读成 x 乘 1）。
     */
    private fun foldScriptDigits(text: String): String {
        if (text.none { it in SCRIPT_CHARS }) return text
        val out = StringBuilder(text.length)
        for (ch in text) {
            val mapped = SCRIPT_CHARS[ch]
            if (mapped == null) out.append(ch) else out.append(mapped)
        }
        return out.toString()
    }

    private val SCRIPT_CHARS: Map<Char, Char> = buildMap {
        "0123456789".forEachIndexed { i, c ->
            put((0x2080 + i).toChar(), c) // 下标 ₀–₉
            put((0x2070 + i).toChar(), c) // 上标 ⁰ ⁴–⁹
        }
        put('\u00B9', '1') // 上标 ¹
        put('\u00B2', '2') // 上标 ²
        put('\u00B3', '3') // 上标 ³
        put('\u207A', '+')
        put('\u207B', '-')
        put('\u208A', '+')
        put('\u208B', '-')
    }

    /** 单行化学式长度上限：再长基本是题干或表格，不在本通道范围。 */
    private const val MAX_LENGTH = 400
}

/**
 * 递归下降解析。每一步不合子集就抛 [NotChemFormulaException]，由 [ChemFormula] 吞掉。
 */
internal class ChemParser(private val src: String) {

    private var pos = 0

    /** 括号嵌套深度（05-12：防 StackOverflow，超阈值抛可读错误）。 */
    private var depth = 0

    /** 出现过的化学特征，用来把「像化学式」和「就是化学式」区分开。 */
    val triggers: MutableSet<String> = mutableSetOf()

    fun parse(): List<ChemUnit> {
        val units = mutableListOf<ChemUnit>()
        units.add(parseSpeciesUnit())
        while (hasMore()) {
            units.add(ChemUnit.Connector(readConnector()))
            units.add(parseSpeciesUnit())
        }
        return units
    }

    /** 跳过空白后还有没有内容。 */
    private fun hasMore(): Boolean {
        skipSpaces()
        return pos < src.length
    }

    /** 一个物种：可选系数 + 一段构件。 */
    private fun parseSpeciesUnit(): ChemUnit {
        skipSpaces()
        val coefficient = readDigits().ifEmpty { null }
        val pieces = parsePieces(stopAtClose = null)
        if (pieces.isEmpty()) throw NotChemFormulaException("这里没有化学式")
        return ChemUnit.Species(coefficient, pieces)
    }

    // -------------------------------------------------------------- 构件序列

    private fun parsePieces(stopAtClose: Char?): List<ChemPiece> {
        val pieces = mutableListOf<ChemPiece>()
        while (!piecesDone(stopAtClose)) {
            val ch = src[pos]
            if (ch == ')' || ch == ']') throw NotChemFormulaException("括号不配对")
            pieces.add(parsePiece())
        }
        return pieces
    }

    /** 这一段构件是否到此为止：到结尾、遇到本层的右括号、或遇到物种之间的连接符。 */
    private fun piecesDone(stopAtClose: Char?): Boolean {
        skipSpaces()
        if (pos >= src.length) return true
        val ch = src[pos]
        if (stopAtClose != null && ch == stopAtClose) return true
        return isSeparator(ch)
    }

    /** `+ = → ⇌ ←` 与 `->` `<-` 都是物种之间的分隔，不属于任何一个物种；`==` 是双键，留到构件层。 */
    private fun isSeparator(ch: Char): Boolean = when (ch) {
        '+', '→', '⇌', '←' -> true
        '=' -> src.getOrNull(pos + 1) != '='
        '-' -> src.getOrNull(pos + 1) == '>'
        else -> false
    }

    private fun parsePiece(): ChemPiece {
        val ch = src[pos]
        return when {
            ch == '(' || ch == '[' -> parseGroup(ch)
            // 结晶水点：`.` 是标准写法，教材排版常用中点 `·`（U+00B7）或数学点乘 `⋅`
            // （U+22C5），三种都按结晶水读（`CuSO4·5H2O`）。
            ch == '.' || ch == '·' || ch == '⋅' -> parseHydrate()
            ch == '↑' || ch == '↓' -> {
                pos++
                triggers.add("gas")
                ChemPiece.GasArrow(ch)
            }
            ch == '#' -> {
                pos++
                triggers.add("bond")
                ChemPiece.Bond(ChemBond.TRIPLE)
            }
            ch == '=' && pos + 1 < src.length && src[pos + 1] == '=' -> {
                pos += 2
                triggers.add("bond")
                ChemPiece.Bond(ChemBond.DOUBLE)
            }
            ch == 'Δ' || ch == '△' -> {
                pos++
                triggers.add("heat")
                ChemPiece.Heat
            }
            ch.isUpperCase() -> parseElement()
            else -> throw NotChemFormulaException("不属于化学式子集：'$ch'")
        }
    }

    private fun parseElement(): ChemPiece {
        val start = pos
        pos++
        var symbol = src.substring(start, pos)
        if (pos < src.length && src[pos].isLowerCase()) {
            val two = symbol + src[pos]
            if (ChemElements.isElement(two)) {
                pos++
                symbol = two
            }
        }
        if (!ChemElements.isElement(symbol)) {
            throw NotChemFormulaException("不是元素符号：'$symbol'")
        }
        val digits = readDigits()
        if (digits.isNotEmpty()) triggers.add("subscript")
        val (charge, count) = parseCharge(digits)
        return ChemPiece.Element(symbol, count, charge)
    }

    /**
     * 括号组。先看一种特例：括号里只有小写状态字母（`(l)`、`(aq)`）——那是物理状态
     * 标注，不是化学基团，按状态标注出方。
     */
    private fun tooDeep(): Nothing =
        throw NotChemFormulaException("化学式括号嵌套过深（超过 $MAX_DEPTH 层），已中止")

    private fun parseGroup(open: Char): ChemPiece {
        depth++
        if (depth > MAX_DEPTH) tooDeep()
        return try {
            val close = if (open == '(') ')' else ']'
            val closeIndex = src.indexOf(close, pos + 1)
            if (closeIndex < 0) throw NotChemFormulaException("括号没有闭合")
            val body = src.substring(pos + 1, closeIndex)
            if (body in STATES) {
                pos = closeIndex + 1
                triggers.add("state")
                return ChemPiece.StateLabel(body)
            }
            pos++ // 吃掉左括号
            val inner = parsePieces(stopAtClose = close)
            if (pos >= src.length || src[pos] != close) throw NotChemFormulaException("括号没有闭合")
            pos++
            val digits = readDigits()
            if (digits.isNotEmpty()) triggers.add("subscript")
            val (charge, count) = parseCharge(digits)
            ChemPiece.Group(open, close, inner, count, charge)
        } finally {
            depth--
        }
    }

    /** `.5` 这类结晶水点：后面直接跟下一个物种的系数。 */
    private fun parseHydrate(): ChemPiece {
        pos++
        triggers.add("hydrate")
        return ChemPiece.Hydrate(readDigits().ifEmpty { null })
    }

    // -------------------------------------------------------------- 数字与电荷

    private fun readDigits(): String {
        val start = pos
        while (pos < src.length && src[pos].isDigit()) pos++
        return src.substring(start, pos)
    }

    /**
     * 电荷与下标的拆分。同一串数字既可能是下标又可能带电荷，按铁律处理：
     * - `^2-`：显式电荷，数字是电荷数；
     * - 数字后紧跟 `+`/`-` 且其后不是字母/括号：最后一位是电荷数，前面的才是下标
     *   （`SO42-` → 下标 4、电荷 2−；`Mg2+` → 无下标、电荷 2+）；
     * - 只有一个 `+`/`-`：单位电荷（`Na+`、`Cl-`）。
     * 返回（电荷，下标）。
     */
    private fun parseCharge(digits: String): Pair<ChemCharge?, String?> {
        if (pos < src.length && src[pos] == '^') {
            pos++
            val magnitude = readDigits().ifEmpty { "1" }.toIntOrNull() ?: 1
            val positive = requireSign() == '+'
            triggers.add("charge")
            return ChemCharge(magnitude, positive) to digits.ifEmpty { null }
        }
        val ch = src.getOrNull(pos) ?: return null to digits.ifEmpty { null }
        if (ch != '+' && ch != '-') return null to digits.ifEmpty { null }
        if (!endsSpeciesHere(pos + 1)) return null to digits.ifEmpty { null }
        pos++
        triggers.add("charge")
        val (magnitude, count) = splitChargeDigits(digits)
        return ChemCharge(magnitude, ch == '+') to count
    }

    private fun requireSign(): Char {
        val ch = src.getOrNull(pos) ?: throw NotChemFormulaException("^ 后缺少电荷符号")
        if (ch != '+' && ch != '-') throw NotChemFormulaException("^ 后缺少电荷符号")
        pos++
        return ch
    }

    /** 电荷号后面若不是空白/结尾/运算符/右括号，说明它是二元加号（`2H2+O2`），不是电荷。 */
    private fun endsSpeciesHere(index: Int): Boolean {
        val next = src.getOrNull(index) ?: return true
        if (next.isWhitespace()) return true
        if (next == ')' || next == ']') return true
        return isSeparator(next) || next == '↑' || next == '↓' || next == '.'
    }

    private fun splitChargeDigits(digits: String): Pair<Int, String?> = when {
        digits.isEmpty() -> 1 to null
        digits.length == 1 -> digits.toInt() to null
        else -> digits.last().digitToInt() to digits.dropLast(1)
    }

    // -------------------------------------------------------------- 连接符

    private fun readConnector(): String {
        val ch = src[pos]
        if (ch == '-' && src.getOrNull(pos + 1) == '>') {
            pos += 2
            return "→"
        }
        if (ch == '<' && src.getOrNull(pos + 1) == '-') {
            pos += 2
            return "←"
        }
        if (ch in CONNECTORS) {
            pos++
            return ch.toString()
        }
        throw NotChemFormulaException("不认识的分隔符：'$ch'")
    }

    private fun skipSpaces() {
        while (pos < src.length && src[pos].isWhitespace()) pos++
    }

    private companion object {
        const val MAX_DEPTH = 200

        /** 物理状态缩写；大小写固定，En 里只有这四种。 */
        val STATES = setOf("s", "l", "g", "aq")

        /** 物种之间的连接符（不含 `->` `<-` 这类两字符写法，那两个在上面的分支里）。 */
        val CONNECTORS = setOf('+', '=', '→', '⇌', '←')
    }
}
