/*
 * BrailleSegmenter - 盲文分词规则引擎（Kotlin 版）。
 * 与 Java 版一致：书名号内连写 + 数字整体保护 + 专名 addWord + jieba DAG 分词
 * + 后附成分合并 + 四字词 2+2 语节分写 + 黑白名单 + 化学式保护。
 * 输出"带词间空格的文本"并给出 原始<->分段 位置映射（供 textToBraillePositions 修正）。
 */

package com.googlecode.eyesfree.braille.service.translate

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.text.Normalizer
import java.util.regex.Pattern

class BrailleSegmenter(private val dict: JiebaDict) {

    // 阳光读屏强制分写词库（对标：一丘之貉 -> 一丘 之 貉）
    private val splitDict = HashMap<String, Array<String>>()
    // 规则词最大长度，限制相邻 token 拼接匹配的窗口。
    private var splitDictMaxLen = 0
    // liblouis 多音字词组：保持词组连续，避免词间空格让 always 规则失效。
    private val protectedPhrases = HashSet<String>()
    private var protectedMaxLen = 0
    // 用户分词覆盖表：显式指定词面应当如何切分，优先级最高。
    private val userSegDict = UserSegDict()
    // 规范连写词表（成语/三音节整体概念/词典词）：命中即整体连写，
    // 优先级高于阳光分写词库——这是「多连少分」方向上的显式决策。
    private val connectDict = HashSet<String>()
    // 连写词最大长度，限制相邻 token 拼接匹配的窗口。
    private var connectMaxLen = 0
    // 成语表（assets/idioms.txt，4~9 字）：命中即整体连写；5~9 字长成语
    // （三天打鱼两天晒网、巧妇难为无米之炊）靠同一张表，匹配取最长命中。
    // 不用 jieba 的 i（成语）标签代替：那 22,192 条四字条目里混着「一切顺利」
    // 「继续发扬」这类短语——两半都是常用双字词，按 12.2.3 该 2+2，靠标签会把
    // 它们一并连写，等于用新错误换旧错误。
    private val idiomSet = HashSet<String>()
    private var idiomMaxLen = 0

    init {
        for (w in SPLIT4) {
            dict.delWord(w)
        }
        for (w in CONNECT) {
            dict.addWord(w, 100000)
        }
        for (w in NAMESET) {
            dict.addWord(w, 100000)
        }
        for (w in SPLIT4_INNER) {
            dict.addWord(w, 100000)
        }
    }

    /** 加载阳光强制分写词库：每行 "词\t分1 分2 分3"。 */
    @Synchronized
    fun loadSplitDict(inputStream: InputStream?) {
        if (inputStream == null) {
            return
        }
        try {
            val br = BufferedReader(InputStreamReader(inputStream, "UTF-8"))
            while (true) {
                val line = br.readLine() ?: break
                val l = line.trim()
                if (l.isEmpty() || l.startsWith("#")) {
                    continue
                }
                val tab = l.indexOf('\t')
                if (tab <= 0) {
                    continue
                }
                val word = l.substring(0, tab)
                val parts = l.substring(tab + 1).trim()
                    .split(" ").filter { it.isNotEmpty() }.toTypedArray()
                // 分写结果必须能无损拼回原词，否则会让位置映射整体错位。
                if (parts.size >= 2 && parts.joinToString("") == word
                    && !splitDict.containsKey(word)) {
                    splitDict[word] = parts
                    if (word.length > splitDictMaxLen) {
                        splitDictMaxLen = word.length
                    }
                }
            }
            br.close()
        } catch (e: Exception) {
            // 词库加载失败不阻塞主流程
        }
    }

    /**
     * 加载规范连写词表：每行一个纯汉字词面，命中即整体连写。
     *
     * 与 [loadSplitDict] 天然冲突（同一个词不可能既连写又分写），
     * 所以加载时把同名词条从分写库里摘除，两者不共存。
     * 这也让「回退」变得简单：不加载这个文件，行为就退回阳光库。
     */
    @Synchronized
    @Throws(java.io.IOException::class)
    fun loadConnectExtra(inputStream: InputStream?): Int {
        if (inputStream == null) {
            return 0
        }
        var added = 0
        // 不做内部吞异常：读词表失败由调用方（TranslatorService）记录 WARN，
        // 否则词表丢了日志里也看不出来。
        BufferedReader(InputStreamReader(inputStream, "UTF-8")).use { br ->
            var firstLine = true
            while (true) {
                var line = br.readLine() ?: break
                if (firstLine) {
                    if (line.isNotEmpty() && line[0] == '\uFEFF') {
                        line = line.substring(1)
                    }
                    firstLine = false
                }
                val w = line.trim()
                if (w.length < 2 || w.startsWith("#")) {
                    continue
                }
                if (w.any { it < '\u4E00' || it > '\u9FFF' }) {
                    continue
                }
                if (connectDict.add(w)) {
                    added++
                    if (w.length > connectMaxLen) {
                        connectMaxLen = w.length
                    }
                    splitDict.remove(w)
                    dict.addWord(w, 100000)
                }
            }
        }
        return added
    }

    /** 加载用户分词词库：每行 "词面\t分片1 分片2"，单字段行表示整体连写。 */
    fun loadUserSegDict(inputStream: InputStream?): Int {
        return userSegDict.load(inputStream)
    }

    /**
     * 加载四字成语表：每行一个纯汉字词面，命中即整体连写。
     *
     * 与 [loadConnectExtra] 同款解析规则（跳注释 / 非纯汉字 / 单字），
     * 单独一张表是因为两者的维护口径不同：连写词表收「词与固定说法」，
     * 这张只收成语词典里的成语；合表会让「这是不是成语」这类判断失去依据。
     *
     * @return 实际新增的条目数
     */
    @Synchronized
    @Throws(java.io.IOException::class)
    fun loadIdioms(inputStream: InputStream?): Int {
        if (inputStream == null) {
            return 0
        }
        var added = 0
        BufferedReader(InputStreamReader(inputStream, "UTF-8")).use { br ->
            var firstLine = true
            while (true) {
                var line = br.readLine() ?: break
                if (firstLine) {
                    if (line.isNotEmpty() && line[0] == '\uFEFF') {
                        line = line.substring(1)
                    }
                    firstLine = false
                }
                val w = line.trim()
                if (w.length < 2 || w.startsWith("#")) {
                    continue
                }
                if (w.any { it < '\u4E00' || it > '\u9FFF' }) {
                    continue
                }
                if (idiomSet.add(w)) {
                    added++
                    if (w.length > idiomMaxLen) {
                        idiomMaxLen = w.length
                    }
                    // 成语优先于分写库：同一词面不再留分写规则。
                    splitDict.remove(w)
                }
            }
        }
        return added
    }

    /**
     * 加载受保护词组（liblouis 中文表 always 规则里的多音字词面）：
     * 每行一个纯汉字词组。分词后若相邻 token 拼起来命中词组，就合并为
     * 一个片段，保证 liblouis 的词组规则能连续匹配。
     */
    @Synchronized
    fun loadProtectedPhrases(inputStream: InputStream?): Int {
        if (inputStream == null) {
            return 0
        }
        var added = 0
        try {
            BufferedReader(InputStreamReader(inputStream, "UTF-8")).use { br ->
                var firstLine = true
                while (true) {
                    var line = br.readLine() ?: break
                    if (firstLine) {
                        if (line.isNotEmpty() && line[0] == '\uFEFF') {
                            line = line.substring(1)
                        }
                        firstLine = false
                    }
                    val w = line.trim()
                    if (w.length < 2 || w.startsWith("#")) {
                        continue
                    }
                    if (w.any { it < '\u4E00' || it > '\u9FFF' }) {
                        continue
                    }
                    if (protectedPhrases.add(w)) {
                        added++
                        if (w.length > protectedMaxLen) {
                            protectedMaxLen = w.length
                        }
                    }
                }
            }
        } catch (e: Exception) {
            // 词表损坏不阻塞分词
        }
        return added
    }

    class Result {
        @JvmField
        var text: String = ""
        @JvmField
        var origToSeg: IntArray = IntArray(0)
        @JvmField
        var segToOrig: IntArray = IntArray(0)
    }

    /**
     * 一个待输出片段。start/end 是原文区间；joinerAt 非负时表示在该
     * 原文位置前插入一个合成连接号 ⠤（用于“字母+汉字”复合词边界）。
     */
    private class Tok(
        val start: Int,
        val end: Int,
        val punct: Boolean,
        val joinerAt: Int = -1
    )

    private fun isPunct(s: String?): Boolean {
        if (s == null || s.isEmpty()) {
            return false
        }
        for (c in s.toCharArray()) {
            if (!PUNCT.contains(c.toString())) {
                return false
            }
        }
        return true
    }

    /** 是否下标数字（₂₃₄...） */
    private fun isSubscript(c: Char): Boolean {
        return c in '\u2080'..'\u2089'
    }

    /** 校验是否为合法化学式（元素表 + 含数字下标）。 */
    private fun isChemFormula(s: String): Boolean {
        if (s.length < 2) {
            return false
        }
        if (!Character.isUpperCase(s[0])) {
            return false
        }
        var hasDigit = false
        var pos = 0
        while (pos < s.length) {
            val c = s[pos]
            if (c in 'A'..'Z') {
                var el = c.toString()
                pos++
                if (pos < s.length && s[pos] in 'a'..'z') {
                    el += s[pos]
                    pos++
                }
                if (!ELEMENTS.contains(el)) {
                    return false
                }
            } else if (c in '0'..'9') {
                hasDigit = true
                pos++
            } else if (isSubscript(c)) {
                hasDigit = true
                pos++
            } else {
                return false
            }
        }
        return hasDigit
    }

    /** 化学式保护：合并相邻 [字母][数字][字母]... token（如 H2O / CO2 / H2SO4）。 */
    private fun mergeChemFormulas(toks: MutableList<Tok>, text: String) {
        if (toks.size < 2) {
            return
        }
        val merged = ArrayList<Tok>()
        var i = 0
        while (i < toks.size) {
            val t = toks[i]
            val ts = text.substring(t.start, t.end)
            if (ts.matches(Regex("[A-Za-z]+"))) {
                val sb = StringBuilder(ts)
                var j = i + 1
                while (j < toks.size) {
                    val tj = toks[j]
                    val tjs = text.substring(tj.start, tj.end)
                    if (tjs.matches(Regex("[A-Za-z0-9\u2080-\u2089]+"))) {
                        sb.append(tjs)
                        j++
                    } else {
                        break
                    }
                }
                if (j - i > 1 && isChemFormula(sb.toString())) {
                    merged.add(Tok(t.start, toks[j - 1].end, false))
                    i = j
                    continue
                }
            }
            merged.add(t)
            i++
        }
        toks.clear()
        toks.addAll(merged)
    }

    /**
     * 合并相邻的 ASCII/全角字母数字 token，保证 MP3、A4、3D、COVID-19、
     * C3PO 这类标识符不会被拆成多个盲文词。只合并原文中真正相邻的 token，
     * 因此不会跨标点或空格粘连。
     */
    private fun mergeAsciiAlnum(toks: MutableList<Tok>, text: String) {
        if (toks.size < 2) {
            return
        }
        val merged = ArrayList<Tok>(toks.size)
        var i = 0
        while (i < toks.size) {
            val first = toks[i]
            if (!ALNUM_RE.matches(text.substring(first.start, first.end))) {
                merged.add(first)
                i++
                continue
            }
            var end = first.end
            var j = i + 1
            while (j < toks.size && toks[j].start == end
                && ALNUM_RE.matches(text.substring(toks[j].start, toks[j].end))) {
                end = toks[j].end
                j++
            }
            merged.add(Tok(first.start, end, false))
            i = j
        }
        toks.clear()
        toks.addAll(merged)
    }

    /**
     * 数字 + 字母单位：把紧邻的「数字 token + 纯字母 token」合成一个词，
     * 如 3.5kg / 1.5cm / 100mg。整数形式（3kg）已由 [mergeAsciiAlnum]
     * 覆盖，这里补上带小数、千分位或全角分隔符的数字。
     *
     * 与 Brailix 一致，不维护单位白名单：数字后紧邻的拉丁字母串一律
     * 连写（3.5foo 与 3.5kg 结构相同）。字母串之后的汉字仍走词间
     * 空格（3.5kg 重）。百分数（50%）是完整词，不参与合并。
     */
    private fun mergeNumberUnit(toks: MutableList<Tok>, text: String) {
        if (toks.size < 2) {
            return
        }
        val merged = ArrayList<Tok>(toks.size)
        var i = 0
        while (i < toks.size) {
            val first = toks[i]
            var end = first.end
            var j = i + 1
            if (!first.punct && isNumberSurface(text, first)) {
                while (j < toks.size && toks[j].start == end && !toks[j].punct
                    && FOREIGN_LETTER_RE.matches(
                        text.substring(toks[j].start, toks[j].end)
                    )) {
                    end = toks[j].end
                    j++
                }
            }
            if (j > i + 1) {
                merged.add(Tok(first.start, end, false))
            } else {
                merged.add(first)
            }
            i = j
        }
        toks.clear()
        toks.addAll(merged)
    }

    /**
     * 受保护词组合并：把相邻 token 拼成的最长词面命中 [protectedPhrases]
     * 时合并为一个片段。用户分词词库显式要求切开同一词面时不合并。
     */
    private fun mergeProtectedPhrases(toks: MutableList<Tok>, text: String) {
        if (protectedPhrases.isEmpty() || protectedMaxLen < 2 || toks.size < 2) {
            return
        }
        val merged = ArrayList<Tok>(toks.size)
        var i = 0
        while (i < toks.size) {
            val first = toks[i]
            if (first.punct) {
                merged.add(first)
                i++
                continue
            }
            var end = first.end
            var bestEnd = -1
            var bestNext = i + 1
            var j = i + 1
            while (j < toks.size) {
                val t = toks[j]
                if (t.punct || t.start != end) {
                    break
                }
                end = t.end
                if (end - first.start > protectedMaxLen) {
                    break
                }
                val cand = text.substring(first.start, end)
                if (protectedPhrases.contains(cand) && !userSegDict.isSplit(cand)) {
                    bestEnd = end
                    bestNext = j + 1
                }
                j++
            }
            if (bestEnd > 0) {
                merged.add(Tok(first.start, bestEnd, false))
                i = bestNext
            } else {
                merged.add(first)
                i++
            }
        }
        toks.clear()
        toks.addAll(merged)
    }

    /**
     * 字母/汉字复合词边界：相邻的外文字母 token 与汉字 token 在原文中
     * 直接相接，且拼接后的词面命中复合词表时，把两者合并并在边界插入
     * 连接号 ⠤（U+2824，点 36）。未命中的组合（A4纸、3D打印）保持
     * 词间空格；复合词表故意保持精简，漏词只会退回原有空格行为。
     */
    private fun mergeLetterHanziCompounds(toks: MutableList<Tok>, text: String) {
        if (toks.isEmpty()) {
            return
        }
        val merged = ArrayList<Tok>(toks.size)
        var i = 0
        while (i < toks.size) {
            val cur = toks[i]
            // jieba 词典本身可能已收有整词（如「γ射线」），此时没有相邻
            // token 可供匹配，需要在单词内部找到字母/汉字边界。
            if (!cur.punct) {
                val surface = text.substring(cur.start, cur.end)
                val boundary = compoundBoundaryIn(surface)
                if (boundary > 0 && isCompoundKey(surface)) {
                    merged.add(Tok(cur.start, cur.end, false, cur.start + boundary))
                    i++
                    continue
                }
            }
            if (i + 1 < toks.size) {
                val next = toks[i + 1]
                if (!cur.punct && !next.punct && cur.end == next.start) {
                    val a = text.substring(cur.start, cur.end)
                    val b = text.substring(next.start, next.end)
                    if (isLetterHanziCompound(a, b)) {
                        merged.add(Tok(cur.start, next.end, false, next.start))
                        i += 2
                        continue
                    }
                }
            }
            merged.add(cur)
            i++
        }
        toks.clear()
        toks.addAll(merged)
    }

    private fun isLetterHanziCompound(a: String, b: String): Boolean {
        val letterThenHanzi = FOREIGN_LETTER_RE.matches(a) && HANZI_RE.matches(b)
        val hanziThenLetter = HANZI_RE.matches(a) && FOREIGN_LETTER_RE.matches(b)
        if (!letterThenHanzi && !hanziThenLetter) {
            return false
        }
        return isCompoundKey(a + b)
    }

    /** 全角字母按半角查表（Ｘ光 -> X光），输出仍保留原文写法。 */
    private fun isCompoundKey(s: String): Boolean {
        if (s.length < 2) {
            return false
        }
        val key = Normalizer.normalize(s, Normalizer.Form.NFKC)
        return key in LETTER_HANZI_COMPOUNDS
    }

    /**
     * 返回单词内部字母→汉字或汉字→字母的交界下标（0 表示无交界）。
     * 复合词只有一侧是连续外文字母，因此最长字母前缀/后缀即可定位。
     */
    private fun compoundBoundaryIn(s: String): Int {
        var k = 0
        while (k < s.length && isForeignLetter(s[k])) {
            k++
        }
        if (k > 0 && k < s.length && HANZI_RE.matches(s.substring(k))) {
            return k
        }
        var h = 0
        while (h < s.length && isHanzi(s[h])) {
            h++
        }
        if (h > 0 && h < s.length && FOREIGN_LETTER_RE.matches(s.substring(h))) {
            return h
        }
        return 0
    }

    private fun isForeignLetter(c: Char): Boolean {
        return (c in 'A'..'Z') || (c in 'a'..'z') ||
            (c in '\uFF21'..'\uFF3A') || (c in '\uFF41'..'\uFF5A') ||
            (c in '\u0391'..'\u03A9') || (c in '\u03B1'..'\u03C9')
    }

    private fun isHanzi(c: Char): Boolean {
        return (c in '\u3400'..'\u4DBF') || (c in '\u4E00'..'\u9FFF') ||
            (c in '\uF900'..'\uFAFF')
    }

    /**
     * 数字/汉字边界：
     * - 数字后紧跟汉字 → 连接号 ⠤（10页 -> 10⠤页、3个 -> 3⠤个），
     *   避免数字格与汉字首格混淆；百分数（50%）本身是完整词，后面仍用空格；
     * - 年份标记「年」按规范直接连写（2026年），不加连接号；
     * - 反向「汉字 + 数字」默认仍是词间空格，只有序数前缀「第」直接连写
     *   （第3 / 第2026年）。
     */
    private fun mergeNumberHanziBounds(toks: MutableList<Tok>, text: String) {
        if (toks.isEmpty()) {
            return
        }
        val merged = ArrayList<Tok>(toks.size)
        var i = 0
        while (i < toks.size) {
            val cur = toks[i]
            var end = cur.end
            var joiner = -1
            var nextIndex = i + 1
            // 序数前缀「第」+ 数字：直接连写，不留空格。
            if (!cur.punct) {
                val curSurface = text.substring(cur.start, cur.end)
                if (HANZI_RE.matches(curSurface) && curSurface.endsWith("第")
                    && nextIndex < toks.size) {
                    val n = toks[nextIndex]
                    if (!n.punct && n.start == end && isNumberSurface(text, n)) {
                        end = n.end
                        nextIndex++
                    }
                }
            }
            // 数字 + 汉字：连接号；「年」直接连写；百分数不连接。
            val numTok = toks[nextIndex - 1]
            if (!numTok.punct && isNumberSurface(text, numTok)
                && nextIndex < toks.size) {
                val h = toks[nextIndex]
                if (!h.punct && h.start == end) {
                    val hanzi = text.substring(h.start, h.end)
                    if (HANZI_RE.matches(hanzi)) {
                        end = h.end
                        joiner = if (hanzi == "年") -1 else h.start
                        nextIndex++
                    }
                }
            }
            if (nextIndex > i + 1) {
                merged.add(Tok(cur.start, end, false, joiner))
                i = nextIndex
                continue
            }
            merged.add(cur)
            i++
        }
        toks.clear()
        toks.addAll(merged)
    }

    /** 纯数字 token（可带小数/千分位/百分号）；字母数字混合词不算。 */
    private fun isNumberSurface(text: String, tok: Tok): Boolean {
        val s = text.substring(tok.start, tok.end)
        if (s.endsWith('%') || s.endsWith('％')) {
            return false
        }
        return NUM_PAT.matcher(s).matches()
    }

    /** 普通段：先保护 URL/邮箱，再做数字/字母分段与 jieba。 */
    private fun addPlainTokens(toks: MutableList<Tok>, text: String, from: Int, to: Int) {
        if (from >= to) {
            return
        }
        val seg = text.substring(from, to)
        val pm = PROTECTED_RE.matcher(seg)
        var last = 0
        while (pm.find()) {
            addNumberAndLetterTokens(toks, text, from + last, from + pm.start())
            toks.add(Tok(from + pm.start(), from + pm.end(), false))
            last = pm.end()
        }
        addNumberAndLetterTokens(toks, text, from + last, to)
    }

    /** 数字整体保护后，非数字段走字母保护与 jieba。 */
    private fun addNumberAndLetterTokens(
        toks: MutableList<Tok>, text: String, from: Int, to: Int
    ) {
        if (from >= to) {
            return
        }
        val seg = text.substring(from, to)
        val nm = NUM_PAT.matcher(seg)
        var last = 0
        while (nm.find()) {
            addLetterTokens(toks, text, from + last, from + nm.start())
            toks.add(Tok(from + nm.start(), from + nm.end(), false)) // 数字整体
            last = nm.end()
        }
        addLetterTokens(toks, text, from + last, to)
    }

    /** 连续 ASCII 字母串整体保护（BrailleBack/HID 等不逐字母切）。 */
    private fun addLetterTokens(toks: MutableList<Tok>, text: String, from: Int, to: Int) {
        if (from >= to) {
            return
        }
        val seg = text.substring(from, to)
        val lm = LETTER_RE.matcher(seg)
        var last = 0
        while (lm.find()) {
            addJiebaTokens(toks, text, from + last, from + lm.start())
            toks.add(Tok(from + lm.start(), from + lm.end(), false))
            last = lm.end()
        }
        addJiebaTokens(toks, text, from + last, to)
    }

    /** jieba 分词 + 用户覆盖 + 附成分合并 + 2+2 分写。 */
    private fun addJiebaTokens(toks: MutableList<Tok>, text: String, from: Int, to: Int) {
        if (from >= to) {
            return
        }
        val seg = text.substring(from, to)
        if (seg.isEmpty()) {
            return
        }
        val raw = dict.segmentWithPos(seg)
        // jieba finalseg 的未登录词识别：只对连续单字且整段不在词典的缓冲区生效，
        // 用户词典命中的词面边界不跨越。
        val words = dict.withHmm(raw, userProtectedBoundaries(raw))
        val merged = ArrayList<Array<String>>()
        // 阳光分写规则切出来的边界：前后附成分合并不得再把它粘回去。
        val splitCuts = HashSet<Int>()
        var wi = 0
        while (wi < words.size) {
            wi = consumeWord(merged, words, wi, splitCuts)
        }
        mergePrefixStems(merged, splitCuts)
        for (w in merged) {
            val ws = from + w[1].toInt()
            val we = from + w[2].toInt()
            toks.add(Tok(ws, we, isPunct(w[0])))
        }
    }

    /**
     * 处理第 [start] 个 token，返回下一个要处理的下标。
     *
     * 优先级：用户词库（显式覆盖）→ 连写词/成语 → 阳光强制分写 → 单 token 规则。
     */
    private fun consumeWord(
        merged: MutableList<Array<String>>,
        words: List<Array<String>>,
        start: Int,
        splitCuts: HashSet<Int>,
    ): Int {
        // 用户词库是显式覆盖：命中后直接按用户分片输出，不再进入
        // 阳光分写、后附成分合并或 2+2 语节规则。
        val userMatch = userSegDict.match(words, start)
        if (userMatch != null) {
            appendPieces(merged, words[start][1].toInt(), userMatch.pieces)
            return userMatch.endIndex
        }
        // 规范连写词表与成语表都按「相邻 token 拼接后最长命中」匹配。
        // 两张表必须一起比长度：`青出于蓝` 在连写词表、`青出于蓝而胜于蓝`
        // 在成语表，先查连写会把 9 字成语截成 4+4。
        val wholeMatch = maxOf(matchConnectRule(words, start), matchIdiomRule(words, start))
        if (wholeMatch > 1) {
            mergeTokens(merged, words, start, wholeMatch)
            return start + wholeMatch
        }
        // 阳光强制分写词库命中：jieba 可能把规则词切成多个 token，
        // 因此按相邻 token 拼接后再匹配，避免规则因前期切分不同而失效。
        val splitMatch = matchSplitRule(words, start)
        if (splitMatch != null) {
            val (parts, consumed) = splitMatch
            appendPieces(merged, words[start][1].toInt(), parts.asList(), splitCuts)
            return start + consumed
        }
        appendPlainWord(merged, words[start], splitCuts)
        return start + 1
    }

    /** 按给定分片输出，起点是 [startPos]（相对本段）。 */
    private fun appendPieces(
        merged: MutableList<Array<String>>,
        startPos: Int,
        parts: List<String>,
        splitCuts: HashSet<Int>? = null,
    ) {
        var pos = startPos
        for (part in parts) {
            val next = pos + part.length
            merged.add(arrayOf(part, pos.toString(), next.toString()))
            pos = next
            splitCuts?.add(next)
        }
    }

    /** 单 token 的本地规则：很好连写、后附成分、四字 2+2；都不命中就原样收下。 */
    private fun appendPlainWord(
        merged: MutableList<Array<String>>,
        w: Array<String>,
        splitCuts: HashSet<Int>,
    ) {
        val word = w[0]
        val ws = w[1].toInt()
        val we = w[2].toInt()
        val prev = merged.lastOrNull()
        if (mergeVeryGood(prev, word, ws, we)) {
            merged[merged.size - 1] = arrayOf("很好", prev!![1], we.toString())
            return
        }
        if (prev != null && canMergeSuffix(word, prev, splitCuts)) {
            merged[merged.size - 1] = arrayOf(prev[0] + word, prev[1], we.toString())
            return
        }
        if (appendQuartered(merged, word, ws, we)) {
            return
        }
        merged.add(w)
    }

    /**
     * jieba 把「很 好」切成两个词，而 CONNECT 又不应强行把「很好」
     * 并在「很 好看」里（否则会得到「很好 看」）。只在「很」+「好」
     * 真正相邻时合并，保留「很好」连写，同时不误伤「很好看」。
     */
    private fun mergeVeryGood(prev: Array<String>?, word: String, ws: Int, we: Int): Boolean =
        prev != null && word == "好" && prev[0] == "很" && prev[2].toInt() == ws && we > ws

    /**
     * 后附成分合并（孩子们 <- 孩子 + 们）。
     *
     * GF 0019 12.2.5 列的后附成分是 子 儿 头 性 者 员 家 手 化 们，
     * 但 性/者/员/家/手/化/师/式 直接动态合并会粘出「待学」「会学」
     * 「近家」这类跨词边界。故只在「合并后确实是词典词」时才合并，
     * 高产的 们/子/儿/头 维持无条件合并（原行为不变）。
     */
    private fun canMergeSuffix(word: String, prev: Array<String>, splitCuts: HashSet<Int>): Boolean {
        if (word.length != 1 || !SUFFIX.contains(word)) return false
        if (isPunct(prev[0]) || NON_STEM.contains(prev[0])) return false
        if (splitCuts.contains(prev[2].toInt())) return false
        if (SUFFIX_ALWAYS.contains(word)) return true
        val combined = prev[0] + word
        return dict.isWord(combined) && !splitDict.containsKey(combined)
    }

    /**
     * 四字词 2+2 语节分写（不在黑白名单/专名，且前2后2各自成词）。
     *
     * 跨拆分点双字（如「二氧化碳」的「氧化」、「氢氧化钠」的「氧化」）：
     * 若它是比两侧半词都高频的真词，说明 2+2 会把一个固定搭配从中间劈开
     * （化学名等），此时保持连写。对照：「风声鹤唳」的「声鹤」非词，照常分写。
     */
    private fun appendQuartered(
        merged: MutableList<Array<String>>,
        word: String,
        ws: Int,
        we: Int,
    ): Boolean {
        if (word.length != 4 || keepsWholeWord(word)) return false
        val a = word.substring(0, 2)
        val b = word.substring(2, 4)
        if (!dict.isWord(a) || !dict.isWord(b)) return false
        val mid = word.substring(1, 3)
        val midFreq = dict.freq(mid)
        if (midFreq > dict.freq(a) && midFreq > dict.freq(b)) return false
        merged.add(arrayOf(a, ws.toString(), (ws + 2).toString()))
        merged.add(arrayOf(b, (ws + 2).toString(), we.toString()))
        return true
    }

    /**
     * 前附成分连写（GF 0019 12.2.5：副 总 非 反 超 老 阿 可 无 半）。
     * 只在「合并后确实是词典词」时合并，避免把「老 来」（他老来）这类
     * 副词/谓词边界粘成「老来」。
     */
    private fun mergePrefixStems(merged: MutableList<Array<String>>, splitCuts: HashSet<Int>) {
        if (merged.size <= 1) return
        val pre = ArrayList<Array<String>>(merged.size)
        var mi = 0
        while (mi < merged.size) {
            val cur = merged[mi]
            if (cur[0].length == 1 && PREFIX.contains(cur[0]) && mi + 1 < merged.size) {
                val nxt = merged[mi + 1]
                if (nxt[1].toInt() == cur[2].toInt() &&
                    !splitCuts.contains(cur[2].toInt()) &&
                    dict.isWord(cur[0] + nxt[0]) &&
                    !splitDict.containsKey(cur[0] + nxt[0])
                ) {
                    pre.add(arrayOf(cur[0] + nxt[0], cur[1], nxt[2]))
                    mi += 2
                    continue
                }
            }
            pre.add(cur)
            mi++
        }
        merged.clear()
        merged.addAll(pre)
    }

    /**
     * 用户词典命中的 token 区间不能被子 HMM 合并跨越：用户词条只在 token
     * 边界上匹配，一旦边界被合并，词条就会失效。返回 true 的下标 i 表示
     * 第 i 个 token 之前不允许合并。
     */
    private fun userProtectedBoundaries(words: List<Array<String>>): BooleanArray? {
        if (userSegDict.size() == 0 || words.size < 2) {
            return null
        }
        var any = false
        val blocked = BooleanArray(words.size + 1)
        var i = 0
        while (i < words.size) {
            val m = userSegDict.match(words, i)
            if (m == null) {
                i++
                continue
            }
            var b = i
            while (b <= m.endIndex && b < blocked.size) {
                blocked[b] = true
                b++
            }
            any = true
            i = m.endIndex
        }
        return if (any) blocked else null
    }

    /**
     * 从 jieba 的第 start 个 token 起，按相邻 token 拼接匹配阳光分写规则。
     * 返回命中的规则分段和消耗的 token 数；多个候选取最长匹配。
     * CONNECT 中的连写词优先，不允许被阳光规则拆开。
     */
    private fun matchSplitRule(
        words: List<Array<String>>, start: Int
    ): Pair<Array<String>, Int>? {
        if (splitDict.isEmpty() || splitDictMaxLen <= 0) {
            return null
        }
        val sb = StringBuilder()
        var end = start
        var best: Pair<Array<String>, Int>? = null
        while (end < words.size && sb.length < splitDictMaxLen) {
            sb.append(words[end][0])
            if (sb.length > splitDictMaxLen) {
                break
            }
            val cand = sb.toString()
            val parts = splitDict[cand]
            if (parts != null && !CONNECT.contains(cand) && !connectDict.contains(cand)
                && !idiomSet.contains(cand)) {
                best = Pair(parts, end - start + 1)
            }
            end++
        }
        return best
    }

    /**
     * 四字词是否不允许走 2+2 语节分写：内置黑白名单、专名表、
     * 分写后要保留的内部词，以及规范连写词表里的成语。
     */
    private fun keepsWholeWord(word: String): Boolean {
        // 一般规则 4：单音节重叠并列结构（AABB，如「高高兴兴」）连写，
        // 不能走 2+2 语节分写（否则会拆成「高高 兴兴」）。
        // 双音节词重叠（ABAB，如「讨论讨论」）按规则要分写，正好由 2+2 完成。
        if (word.length == 4 && word[0] == word[1] && word[2] == word[3]) {
            return true
        }
        return CONNECT.contains(word) || SPLIT4.contains(word) ||
            NAMESET.contains(word) || SPLIT4_INNER.contains(word) ||
            connectDict.contains(word) || idiomSet.contains(word)
    }

    /**
     * 从 jieba 的第 start 个 token 起，按相邻 token 拼接匹配规范连写词表。
     * 返回可合并的 token 个数（0 表示未命中）。取最长匹配，避免
     * 「一席话」被更短的「一席」抢先命中。
     */
    private fun matchConnectRule(words: List<Array<String>>, start: Int): Int {
        if (connectDict.isEmpty() || connectMaxLen <= 0) {
            return 0
        }
        val sb = StringBuilder()
        var end = start
        var best = 0
        while (end < words.size && sb.length < connectMaxLen) {
            sb.append(words[end][0])
            if (sb.length > connectMaxLen) {
                break
            }
            if (connectDict.contains(sb.toString())) {
                best = end - start + 1
            }
            end++
        }
        return best
    }

    /** 从第 start 个 token 起按相邻拼接匹配成语表，返回可合并的 token 个数。 */
    private fun matchIdiomRule(words: List<Array<String>>, start: Int): Int {
        if (idiomSet.isEmpty() || idiomMaxLen <= 0) {
            return 0
        }
        val sb = StringBuilder()
        var end = start
        var best = 0
        while (end < words.size && sb.length < idiomMaxLen) {
            sb.append(words[end][0])
            if (sb.length > idiomMaxLen) {
                break
            }
            if (idiomSet.contains(sb.toString())) {
                best = end - start + 1
            }
            end++
        }
        return best
    }

    /** 把 words[from ..< from+count] 拼成一个片段追加进 merged（保留原文区间）。 */
    private fun mergeTokens(
        merged: MutableList<Array<String>>, words: List<Array<String>>, from: Int, count: Int
    ) {
        val surface = StringBuilder()
        for (k in 0 until count) {
            surface.append(words[from + k][0])
        }
        merged.add(
            arrayOf(surface.toString(), words[from][1], words[from + count - 1][2])
        )
    }

    /** 主入口：分词并生成带空格文本 + 位置映射。 */
    fun segment(text: String?): Result {
        val r = Result()
        if (text == null || text.isEmpty()) {
            r.text = if (text == null) "" else text
            r.origToSeg = IntArray(0)
            r.segToOrig = IntArray(0)
            return r
        }
        val toks = ArrayList<Tok>()
        val bm = BOOK_RE.matcher(text)
        var last = 0
        while (bm.find()) {
            addPlainTokens(toks, text, last, bm.start())
            // 《书名》 -> 《 + 书名(整体) + 》
            toks.add(Tok(bm.start(), bm.start() + 1, true))   // 《
            toks.add(Tok(bm.start() + 1, bm.end() - 1, false)) // 书名整体
            toks.add(Tok(bm.end() - 1, bm.end(), true))        // 》
            last = bm.end()
        }
        addPlainTokens(toks, text, last, text.length)

        // 多音字词组保护：liblouis always 规则要求词组连续出现。
        mergeProtectedPhrases(toks, text)

        // 字母数字标识符（MP3/A4/3D/COVID-19）与化学式保护
        mergeAsciiAlnum(toks, text)
        mergeNumberUnit(toks, text)
        mergeChemFormulas(toks, text)
        mergeLetterHanziCompounds(toks, text)
        mergeNumberHanziBounds(toks, text)

        // 拼装带空格文本 + 映射
        val sb = StringBuilder()
        val L = text.length
        val origToSeg = IntArray(L)
        origToSeg.fill(-1)
        var prevWord = false
        for (t in toks) {
            if (t.punct) {
                sb.append(text, t.start, t.end)
                prevWord = false
            } else {
                if (prevWord) {
                    sb.append(' ')
                }
                for (i in t.start until t.end) {
                    if (i == t.joinerAt) {
                        sb.append(CONNECTOR)
                    }
                    sb.append(text[i])
                    origToSeg[i] = sb.length - 1
                }
                prevWord = true
            }
        }
        // 未覆盖的原始字符（如孤立标点 token 之外的）兜底
        val M = sb.length
        val segToOrig = IntArray(M)
        segToOrig.fill(-1)
        for (i in 0 until L) {
            val sp = origToSeg[i]
            if (sp >= 0) {
                segToOrig[sp] = i
            }
        }
        // 空格位置映射到前一个原始字符；未映射位置兜底
        var lastOrig = -1
        for (i in 0 until M) {
            if (segToOrig[i] >= 0) {
                lastOrig = segToOrig[i]
            } else {
                segToOrig[i] = if (lastOrig >= 0) lastOrig else 0
            }
        }
        r.text = sb.toString()
        r.origToSeg = origToSeg
        r.segToOrig = segToOrig
        return r
    }

    companion object {
        private const val LOG_TAG = "BrailleSegmenter"

        // 应分写的四字整体词（GF 0019 12.2.3 按词语分写）—— 从词典删除。
        // 注意：这里只放「非成语」的四字词语。成语按国家通用盲文一律整体连写，
        // 即便它在旧国标 12.2.3 的示例里被拆成 2+2（风声鹤唳 → 风声/鹤唳），
        // 也不能照抄——那份示例本身就是被钟经华文章点名的错例。
        private val SPLIT4_ARR = arrayOf(
            "中华人民共和国", "无缝钢管", "劳动模范",
            "特殊教育词典", "环境保护规划", "生产关系", "人民共和国"
        )
        // 应连写的词（12.2.1/2.2/2.4/2.5/2.6）—— 强制成词
        private val CONNECT_ARR = arrayOf(
            "孩子们", "艺术家", "科学性", "超声波", "好用", "山上", "每年", "对不起", "一刀切",
            "中小学", "图书馆", "大红花", "研究生院", "高锰酸钾", "古生物学家",
            // 点显器/无障碍领域常用词
            "点显器", "盲文点显器", "视障", "视障人士", "读屏", "读屏软件", "老人们",
            "秋高气爽", "山清水秀", "风和日丽", "兴高采烈", "实事求是", "脚踏实地",
            "层出不穷", "鸟语花香", "万紫千红", "欣欣向荣", "蒸蒸日上", "络绎不绝",
            // 数理化: 分数连写 + 复合单位整体（电脑版已验证）
            "二分之一", "三分之一", "四分之一", "五分之一", "六分之一", "七分之一", "八分之一",
            "九分之一", "十分之一", "百分之一", "千分之一", "三分之二", "四分之三", "五分之二",
            "五分之三", "五分之四", "六分之五",
            "米每秒", "千米每小时", "克每升", "千克每立方米", "牛每米", "焦耳每千克", "安培每米",
            "伏特每米", "弧度每秒", "平方米每秒", "千克每平方米", "摩尔每升", "瓦特每平方米"
        )
        // 多音字读音优先：这些词被阳光分写规则拆开后，liblouis 无法跨空格
        // 命中整词 always 规则，会退回单字默认读音（重 zhòng / 为 wèi /
        // 当 dāng / 处 chù / 占 zhān / 地 dì），因此必须保持连写。
        private val POLYPHONE_CONNECT_ARR = arrayOf(
            "地处", "甘当", "每当", "敢当", "只当", "该当", "正当", "霍地",
            "为生", "为主", "为重", "为伍", "独占", "重返", "重建"
        )
        // 分写内部词（12.2.3 分写后需要的内部双字词）
        private val SPLIT4_INNER_ARR = arrayOf(
            "风声", "鹤唳", "草木", "皆兵", "中华", "人民", "共和国", "劳动", "模范", "无缝", "钢管"
        )
        // 专名词表（人名/音译/机构）—— 强制成词
        private val NAMES_ARR = arrayOf(
            "塞维利亚", "德沃夏克", "勃拉姆斯", "安塞尔米", "忽必力", "朱良春", "卫鞅", "汤姆生",
            "霍金", "刘柏龄", "侯彪", "庄王", "斯美塔那", "哈森姆", "维京古尔", "卡达西亚", "桑托斯",
            "博尔顿", "史蒂文", "舒马赫", "硕贝德", "汪美成", "黄道亮", "习近平", "灵娃", "埃特纳火山",
            "汤因比", "马克思", "恩格斯", "列宁", "斯大林", "牛顿", "爱因斯坦", "莎士比亚", "贝多芬",
            "莫扎特", "达芬奇", "亚里士多德", "柏拉图", "苏格拉底", "汉斯利克", "贾宝玉", "林黛玉",
            "中国共产党", "人民代表大会", "无界点显器", "无界点显器(HID)"
        )
        // 只保留高产后缀。性/者/员/家/手/化/度/法/学/论/品 作为构词成分
        // 已由词典覆盖，动态合并会把「待 + 学」「会 + 学」「近 + 家」等
        // 跨词边界错误粘连，因此不再参与后缀合并。
        // GF 0019 12.2.5 的后附成分：子 儿 头 性 者 员 家 手 化 们（+ 师/式）。
        // 性/者/员/家/手/化/师/式 会粘出「待学」「会学」「近家」这类跨词边界，
        // 因此这些只在「合并后是词典词」时才合并（见 addJiebaTokens）。
        private const val SUFFIX_STR = "们子儿头性者员家手化师式"
        // 无条件合并的高产后附成分（原行为，保持既有测试不回归）。
        private const val SUFFIX_ALWAYS_STR = "们子儿头"
        // GF 0019 12.2.5 的前附成分。
        private const val PREFIX_STR = "副总非反超老阿可无半"
        // 不能充当后缀词根的单字虚词/助词/介词。后附成分（们/头/手/家…）
        // 只应与实义词根合并，否则会把「的 + 头」并成「的头」这类跨词连写。
        private const val NON_STEM_STR =
            "的了着过是在和与及或把被让给对从向于而且并但然如若因所之也都就才又还再很更最不没吗呢吧啊呀哦嗯"
        // 化学元素表（118 常用元素，用于化学式校验）
        private val ELEMENTS_ARR = arrayOf(
            "H", "He", "Li", "Be", "B", "C", "N", "O", "F", "Ne", "Na", "Mg", "Al", "Si", "P", "S", "Cl", "Ar",
            "K", "Ca", "Sc", "Ti", "V", "Cr", "Mn", "Fe", "Co", "Ni", "Cu", "Zn", "Ga", "Ge", "As", "Se", "Br",
            "Kr", "Rb", "Sr", "Y", "Zr", "Nb", "Mo", "Tc", "Ru", "Rh", "Pd", "Ag", "Cd", "In", "Sn", "Sb", "Te",
            "I", "Xe", "Cs", "Ba", "La", "Ce", "Pr", "Nd", "Pm", "Sm", "Eu", "Gd", "Tb", "Dy", "Ho", "Er", "Tm",
            "Yb", "Lu", "Hf", "Ta", "W", "Re", "Os", "Ir", "Pt", "Au", "Hg", "Tl", "Pb", "Bi", "Po", "At", "Rn",
            "Fr", "Ra", "Ac", "Th", "Pa", "U", "Np", "Pu", "Am", "Cm", "Bk", "Cf", "Es", "Fm", "Md", "No", "Lr",
            "Rf", "Db", "Sg", "Bh", "Hs", "Mt", "Ds", "Rg", "Cn", "Nh", "Fl", "Mc", "Lv", "Ts", "Og"
        )

        // 字母/汉字复合词（参考 Brailix Studio Apache-2.0 的 compounds 设计，
        // 按同一语义独立整理）。只有这些明确词条使用连接号，未命中退回空格。
        private val LETTER_HANZI_COMPOUND_ARR = arrayOf(
            "x轴", "y轴", "z轴", "X轴", "Y轴", "Z轴",
            "T恤", "T台", "T型",
            "X光", "X射线",
            "B超",
            "U盘", "U盾",
            "pH值",
            "卡拉OK",
            "AA制",
            "维生素A", "维生素B", "维生素C", "维生素D", "维生素E",
            "α粒子", "β粒子", "γ射线", "γ刀"
        )

        // 合成连接号：U+2824 ⠤（点 36）。braille-patterns.cti 已把它定义
        // 为 36，可直接作为文本交给 liblouis。
        private const val CONNECTOR = '\u2824'

        private const val PUNCT_STR =
            "，。、；：？！“”‘’（）《》〈〉—…··,.;:!?()[]{} "

        private val SPLIT4 = HashSet<String>(listOf(*SPLIT4_ARR))
        private val CONNECT = HashSet<String>(listOf(*CONNECT_ARR, *POLYPHONE_CONNECT_ARR))
        private val SUFFIX = HashSet<String>()
        private val SUFFIX_ALWAYS = HashSet<String>()
        private val PREFIX = HashSet<String>()
        private val NON_STEM = HashSet<String>()
        private val PUNCT = HashSet<String>()
        private val NAMESET = HashSet<String>(listOf(*NAMES_ARR))
        private val SPLIT4_INNER = HashSet<String>(listOf(*SPLIT4_INNER_ARR))
        private val ELEMENTS = HashSet<String>(listOf(*ELEMENTS_ARR))
        private val LETTER_HANZI_COMPOUNDS =
            HashSet<String>(listOf(*LETTER_HANZI_COMPOUND_ARR))

        private val NUM_PAT = Pattern.compile(
            "([-－]?[0-9０-９]{1,3}(?:[,，][0-9０-９]{3})+(?:[.．][0-9０-９]+)?[%％]?|[-－]?[0-9０-９]+(?:[.．][0-9０-９]+)?[%％]?)")
        private val BOOK_RE = Pattern.compile("(《[^》]*》)")
        private val LETTER_RE = Pattern.compile("[A-Za-zＡ-Ｚａ-ｚ]+")
        private val PROTECTED_RE = Pattern.compile(
            "(?i)(?:(?:https?|ftp)://|www\\.)[A-Za-z0-9._~:/?#\\[\\]@!&'()*+,;=%-]+" +
                "|[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}")
        private val ALNUM_RE = Regex(
            "[A-Za-z0-9０-９Ａ-Ｚａ-ｚ\\u2080-\\u2089－-]+")
        // 外文字母侧：拉丁字母（半角/全角）+ 希腊字母（α β γ 等）
        private val FOREIGN_LETTER_RE =
            Regex("[A-Za-zＡ-Ｚａ-ｚ\u0391-\u03A9\u03B1-\u03C9]+")
        // 汉字侧：基本区 + 扩展 A + 兼容区
        private val HANZI_RE =
            Regex("[\u3400-\u4DBF\u4E00-\u9FFF\uF900-\uFAFF]+")

        init {
            for (c in SUFFIX_STR.toCharArray()) {
                SUFFIX.add(c.toString())
            }
            for (c in SUFFIX_ALWAYS_STR.toCharArray()) {
                SUFFIX_ALWAYS.add(c.toString())
            }
            for (c in PREFIX_STR.toCharArray()) {
                PREFIX.add(c.toString())
            }
            for (c in NON_STEM_STR.toCharArray()) {
                NON_STEM.add(c.toString())
            }
            for (c in PUNCT_STR.toCharArray()) {
                PUNCT.add(c.toString())
            }
        }
    }
}
