/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 化学式 → 盲文（初中化学口径，规则与点位均来自参考表 chem.* 段）。
 *
 * 与数学通道的区别，正是化学盲文要单独一条通道的原因：
 * - 下标不带上标符号：H₂O 的 2 直接用 Antoine 低位数字 ⠆，没有 ⠡、没有数字符号、没有收尾；
 * - 元素大小写不是「大写号 ⠠ + 字母」那么简单：整串都是单字母元素时，只发一次
 *   化学式指示符 ⠸ 然后裸字母（H₂O → ⠸H⠆O）；含多字母元素时逐元素加 ⠠
 *   （NaCl → ⠠Na ⠠Cl）；多字母元素旁边单独一个单字母元素也加 ⠠，而连续两个以上
 *   单字母元素共用一个 ⠸（NaOH → ⠠Na ⠸OH）；
 * - 带电的物种一律逐元素 ⠠，不发 ⠸（⠸ 是「分子」的标记，不是「离子」的）；
 * - 电荷用 46 前缀的 ⠨，再跟数字号与符号；2+ 的加号前加一个 ⠠ 护栏（⠖ 与低位数字 6 同形）；
 * - 气体 ↑ / 沉淀 ↓ 紧贴化学式，不留空方；结晶水点紧贴；键 ⠶ ⠿ 也紧贴；
 * - 只有 `+`、`=`、反应箭头这类真正的关系符才前后留空方。
 *
 * 不在本文件的：条件文字（点燃、催化剂）翻译、结构式排版、配平。
 */

package com.linxi.brailleback.math

/** 化学式编码入口：不是化学式就返回 null，由调用方继续走数学通道。 */
internal object ChemBraille {

    fun encode(input: String, dotsPerCell: Int): MathBrailleResult? {
        val units = ChemFormula.parseOrNull(input) ?: return null
        val out = mutableListOf<Int>()
        ChemEmitter(out).emitEquation(units)
        val cells = out.toIntArray()
        if (dotsPerCell == 6) {
            cells.forEach { mask ->
                require(mask and 0xC0 == 0) { "6 点位第 7/8 点必须为 0：$mask" }
            }
        }
        val unicode = cells.joinToString("") { (0x2800 + it).toChar().toString() }
        return MathBrailleResult(unicode = unicode, cells = cells, dotsPerCell = dotsPerCell)
    }
}

/** 把解析好的方程式写成点位。 */
private class ChemEmitter(private val out: MutableList<Int>) {

    fun emitEquation(units: List<ChemUnit>) {
        for (unit in units) {
            when (unit) {
                is ChemUnit.Species -> {
                    unit.coefficient?.let { emitNumber(it) }
                    emitPieces(unit.pieces)
                }
                is ChemUnit.Connector -> emitConnector(unit.text)
            }
        }
    }

    // ------------------------------------------------------------------ 物种

    /**
     * 一个物种里的构件：元素与键参与「连写判定」，括号组、结晶水点、箭头、状态
     * 都会断掉当前连写段（与参考实现一致：组和状态各算一段，各自独立决定 ⠸ / ⠠）。
     */
    private fun emitPieces(pieces: List<ChemPiece>) {
        var run = mutableListOf<ChemPiece>()
        for (piece in pieces) {
            if (piece is ChemPiece.Element || piece is ChemPiece.Bond) {
                run.add(piece)
                continue
            }
            flushRun(run)
            run = mutableListOf()
            emitOther(piece)
        }
        flushRun(run)
    }

    private fun emitOther(piece: ChemPiece) {
        when (piece) {
            is ChemPiece.Group -> emitGroup(piece)
            is ChemPiece.Hydrate -> {
                emitSymbol('⋅')
                piece.coefficient?.let { emitNumber(it) }
            }
            is ChemPiece.GasArrow -> emitSymbol(piece.arrow)
            is ChemPiece.StateLabel -> emitStateLabel(piece.text)
            ChemPiece.Heat -> structure("chem.heat")
            is ChemPiece.Element, is ChemPiece.Bond -> Unit // 已由 emitPieces 归入连写段
        }
    }

    /**
     * 一段元素连写（可夹键）的大小写判定：
     * 带电物种逐元素 ⠠；全是单字母元素时一次 ⠸ + 裸字母；含多字母元素时按段走位。
     */
    private fun flushRun(run: List<ChemPiece>) {
        if (run.isEmpty()) return
        val elements = run.filterIsInstance<ChemPiece.Element>()
        val charged = elements.any { it.charge != null }
        if (charged) {
            run.forEach { piece -> emitRunPiece(piece, perElement = true) }
            return
        }
        if (elements.none { it.symbol.length >= 2 }) {
            structure("chem.indicator")
            run.forEach { piece -> emitRunPiece(piece, perElement = false) }
            return
        }
        emitMixedRun(run)
    }

    /** 含多字母元素：连续 ≥2 个单字母元素共用一次 ⠸，孤零零一个 / 多字母元素走 ⠠。 */
    private fun emitMixedRun(run: List<ChemPiece>) {
        var i = 0
        while (i < run.size) {
            val piece = run[i]
            if (piece is ChemPiece.Element && piece.symbol.length == 1) {
                var j = i + 1
                while (j < run.size && run[j] is ChemPiece.Element && (run[j] as ChemPiece.Element).symbol.length == 1) {
                    j++
                }
                if (j - i >= 2) structure("chem.indicator")
                for (k in i until j) emitRunPiece(run[k], perElement = j - i < 2)
                i = j
            } else {
                emitRunPiece(piece, perElement = true)
                i++
            }
        }
    }

    private fun emitRunPiece(piece: ChemPiece, perElement: Boolean) {
        when (piece) {
            is ChemPiece.Element -> emitElement(piece, perElement)
            is ChemPiece.Bond -> when (piece.kind) {
                ChemBond.DOUBLE -> structure("chem.bond_double")
                ChemBond.TRIPLE -> structure("chem.bond_triple")
            }
            else -> emitOther(piece)
        }
    }

    private fun emitElement(element: ChemPiece.Element, perElement: Boolean) {
        if (perElement) structure("letter_prefix.latin_upper")
        for (ch in element.symbol) {
            val table = if (ch.isUpperCase()) MathTables.lettersUpper else MathTables.lettersLower
            val bare = table[ch] ?: throw IllegalArgumentException("元素字母无表项：'$ch'")
            out.add(bare[0])
        }
        element.count?.let { emitLoweredDigits(it) }
        element.charge?.let { emitCharge(it) }
    }

    private fun emitGroup(group: ChemPiece.Group) {
        emitSymbol(group.open)
        emitPieces(group.inner)
        emitSymbol(group.close)
        group.count?.let { emitLoweredDigits(it) }
        group.charge?.let { emitCharge(it) }
    }

    /** 物理状态 (l)/(g)/(s)/(aq)：括号 + 一次拉丁小写前缀 + 裸字母。 */
    private fun emitStateLabel(text: String) {
        emitSymbol('(')
        structure("letter_prefix.latin_lower")
        for (ch in text) {
            val bare = MathTables.lettersLower[ch]
                ?: throw IllegalArgumentException("状态字母无表项：'$ch'")
            out.add(bare[0])
        }
        emitSymbol(')')
    }

    // ------------------------------------------------------------------ 数字

    /** 系数：数字符号 + 基线数字（与数学通道同一口径）。 */
    private fun emitNumber(digits: String) {
        out.add(MathTables.numberSign[0])
        for (ch in digits) {
            val digit = MathTables.digitsUpper[ch]
                ?: throw IllegalArgumentException("数字无表项：'$ch'")
            out.add(digit[0])
        }
    }

    /** 化学下标：Antoine 低位数字，没有下标符号、没有数字符号、没有收尾。 */
    private fun emitLoweredDigits(digits: String) {
        for (ch in digits) {
            val lower = MathTables.digitsLower[ch]
                ?: throw IllegalArgumentException("低位数字无表项：'$ch'")
            out.add(lower[0])
        }
    }

    /** 电荷：⠨ +（数量 ≥2 时）数字号与数字 +（正电且带数量时）⠠ 护栏 + 正负号。 */
    private fun emitCharge(charge: ChemCharge) {
        structure("chem.charge")
        if (charge.magnitude > 1) {
            val magnitude = charge.magnitude.toString()
            out.add(MathTables.numberSign[0])
            for (ch in magnitude) {
                val digit = MathTables.digitsUpper[ch]
                    ?: throw IllegalArgumentException("数字无表项：'$ch'")
                out.add(digit[0])
            }
            if (charge.positive) structure("chem.charge_plus_guard")
        }
        emitSymbol(if (charge.positive) '+' else '-')
    }

    // ------------------------------------------------------------------ 关系符

    /**
     * 关系符留前空方。
     *
     * 反应箭头 `→` 与等号同方（⠶）：这是参考实现的实际输出
     * （`2H2 + O2 -> 2H2O` → `⠼⠃⠸⠓⠆⠀⠖⠸⠕⠆⠀⠶⠼⠃⠸⠓⠆⠕`），
     * 数学表里的右箭头 ⠒⠕ 只在普通数学式子里用。可逆号 ⇌ 走符号表，
     * 逆反应箭头 ← 用化学专用写法 ⠠⠶⠂。
     */
    private fun emitConnector(text: String) {
        spaceBefore()
        when (text) {
            "←" -> structure("chem.arrow_reverse")
            "→" -> emitSymbol('=')
            else -> emitSymbol(text[0])
        }
    }

    // ------------------------------------------------------------------ 出方

    private fun structure(name: String) {
        val cells = MathTables.structures[name]
            ?: throw IllegalArgumentException("结构标记无表项：$name")
        for (cell in cells) out.add(cell[0])
    }

    /** 符号表取点位；ASCII 连字符按 U+2212 减号取（与数学通道同一别名规则）。 */
    private fun emitSymbol(ch: Char) {
        val entry = MathTables.symbols[ch]
            ?: (if (ch == '-') MathTables.symbols['\u2212'] else null)
            ?: throw IllegalArgumentException("符号无表项：'$ch'")
        for (cell in entry.cells) out.add(cell[0])
    }

    private fun spaceBefore() {
        if (out.isNotEmpty() && out.last() != 0) out.add(0)
    }
}
