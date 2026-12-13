package com.linxi.brailleback.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 一到九年级数理化常见写法的覆盖回归。
 *
 * 这批用例来自「各年级真题实测」暴露的踩坑点：整串小数、隐式乘号、前导负号、
 * 悬空单位符号，以及表里没有 ℃ / ″ / µ 时的同义展开。
 */
class MathGradeCoverageTest {

    private fun braille(source: String): String = MathBraille.encode(source).unicode

    // ------------------------------------------------------------------ 数字

    @Test
    fun `整串小数按数字内部小数点出方`() {
        // ⠼ 数字符号 + 0 + 小数点(⠂) + 2 + 5，小数点不再补发数字符号。
        assertEquals("⠼⠚⠂⠃⠑", braille("<math><mn>0.25</mn></math>"))
    }

    @Test
    fun `千分位按数字内部千分位出方`() {
        assertEquals("⠼⠁⠄⠃⠉⠙", braille("<math><mn>1,234</mn></math>"))
    }

    @Test
    fun `科学计数法整条可用`() {
        assertEquals(
            "⠼⠁⠂⠑⠀⠦⠼⠁⠚⠌⠒",
            braille("<math><mn>1.5</mn><mo>×</mo><msup><mn>10</mn><mn>3</mn></msup></math>"),
        )
    }

    // ------------------------------------------------------------------ 线性写法

    @Test
    fun `线性隐式乘号 3x`() {
        assertEquals("⠼⠉⠰⠭⠀⠖⠼⠃⠀⠶⠼⠓", braille("3x+2=8"))
    }

    @Test
    fun `线性隐式乘号 括号与函数`() {
        assertEquals("⠼⠃⠣⠼⠉⠀⠖⠼⠙⠜", braille("2(3+4)"))
        assertEquals("⠼⠃⠫⠎⠣⠰⠭⠜", braille("2sin(x)"))
    }

    @Test
    fun `线性前导负号`() {
        assertEquals("⠤⠼⠃", braille("-2"))
    }

    @Test
    fun `线性负号在括号里`() {
        assertEquals("⠣⠤⠼⠉⠜⠰⠭⠀⠖⠼⠃⠀⠶⠼⠓", braille("(-3)x+2=8"))
    }

    @Test
    fun `线性悬空单位符号`() {
        assertEquals("⠼⠙⠑⠐⠴", braille("45°"))
        assertEquals("⠼⠃⠑⠼⠚⠴", braille("25%"))
    }

    @Test
    fun `分数比加减优先`() {
        assertEquals("⠼⠁⠆⠀⠖⠼⠉", braille("1/2+3"))
    }

    // ------------------------------------------------------------------ 同义展开

    @Test
    fun `摄氏度展开为度符号加 C`() {
        val celsius = braille("<math><mn>20</mn><mo>℃</mo></math>")
        val explicit = braille("<math><mn>20</mn><mo>°</mo><mi>C</mi></math>")
        assertEquals(explicit, celsius)
        assertEquals("⠼⠃⠚⠐⠴⠠⠉", celsius)
    }

    @Test
    fun `角度秒展开为两个分符号`() {
        assertEquals(
            "⠼⠉⠚⠐⠴⠼⠁⠑⠨⠔⠃⠚⠨⠔⠨⠔",
            braille("<math><mn>30</mn><mo>°</mo><mn>15</mn><mo>′</mo><mn>20</mn><mo>″</mo></math>"),
        )
    }

    @Test
    fun `微符号与希腊 mu 同结果`() {
        assertEquals(
            braille("<math><mi>μ</mi><mi>m</mi></math>"),
            braille("<math><mi>µ</mi><mi>m</mi></math>"),
        )
    }

    @Test
    fun `教材乘号点与数学点乘同结果`() {
        // 教材排版写 `x²·x³`（U+00B7），表收的是 `⋅`（U+22C5），读音与含义一致。
        assertEquals(
            braille("<math><msup><mi>x</mi><mn>2</mn></msup><mo>⋅</mo><msup><mi>x</mi><mn>3</mn></msup></math>"),
            braille("<math><msup><mi>x</mi><mn>2</mn></msup><mo>·</mo><msup><mi>x</mi><mn>3</mn></msup></math>"),
        )
    }

    @Test
    fun `圆心按同形圆符号出方 弧仍然报错`() {
        // ⊙ 按参考表里同形圆符号 ◯（⠫⠂）取方，出处写在交付说明里；
        // ⌒ 参考实现也没有点位，继续不编：宁可报错，也不能让读者读到错方。
        assertEquals("⠫⠂⠠⠕", braille("<math><mo>⊙</mo><mi>O</mi></math>"))
        val arc = assertThrows(IllegalArgumentException::class.java) {
            braille("<math><mo>⌒</mo><mi>AB</mi></math>")
        }
        assertTrue(arc.message.orEmpty().contains("⌒"))
    }

    // ------------------------------------------------------------------ 物理与化学

    @Test
    fun `物理常用公式`() {
        assertEquals("⠨⠗⠀⠶⠰⠍⠳⠠⠧", braille("<math><mi>ρ</mi><mo>=</mo><mfrac><mi>m</mi><mi>V</mi></mfrac></math>"))
        assertEquals("⠠⠎⠀⠶⠨⠏⠰⠗⠌⠆", braille("<math><mi>S</mi><mo>=</mo><mi>π</mi><msup><mi>r</mi><mn>2</mn></msup></math>"))
    }

    @Test
    fun `化学方程式`() {
        assertEquals(
            "⠼⠃⠠⠓⠡⠆⠀⠖⠠⠕⠡⠆⠀⠒⠕⠼⠃⠠⠓⠡⠆⠕",
            braille("<math><mn>2</mn><msub><mi>H</mi><mn>2</mn></msub><mo>+</mo><msub><mi>O</mi><mn>2</mn></msub><mo>→</mo><mn>2</mn><msub><mi>H</mi><mn>2</mn></msub><mi>O</mi></math>"),
        )
    }

    // ------------------------------------------------------------------ 线性入口的缺口（219 之后补）

    @Test
    fun `线性小数当一个数读 不再补发数字号`() {
        // 参考实现：1.5 → ⠼⠁⠂⠑；以前小数点被当二元运算符，读成「1 . 5」。
        assertEquals("⠼⠁⠂⠑", braille("1.5"))
        assertEquals("⠼⠚⠂⠃⠑", braille("0.25"))
        assertEquals("⠼⠁⠂⠑⠀⠖⠼⠃", braille("1.5+2"))
    }

    @Test
    fun `函数名后的字母不再逐个拼读`() {
        assertEquals("⠫⠎⠠⠁", braille("sinA"))
        assertEquals("⠫⠉⠠⠁", braille("cosA"))
        assertEquals("⠫⠞⠠⠁", braille("tanA"))
    }

    @Test
    fun `绝对值竖线走表里的 delim 点位`() {
        assertEquals("⠸⠰⠭⠸", braille("|x|"))
    }

    @Test
    fun `三角形与全等 教材几何写法`() {
        assertEquals("⠫⠲⠠⠁⠃⠉⠀⠢⠶⠫⠲⠠⠙⠑⠋", braille("△ABC≌△DEF"))
        assertEquals("⠫⠲⠠⠁⠃⠉", braille("△ABC"))
    }

    @Test
    fun `教材乘点 线性入口也认`() {
        assertEquals("⠰⠁⠄⠰⠃", braille("a·b"))
    }

    @Test
    fun `上标字符展开为线性上标`() {
        assertEquals(braille("x^2"), braille("x²"))
        assertEquals("⠰⠭⠌⠆", braille("x²"))
    }

    @Test
    fun `度分秒 线性入口与标记入口一致`() {
        assertEquals(
            braille("<math><mn>30</mn><mo>°</mo><mn>15</mn><mo>′</mo><mn>20</mn><mo>″</mo></math>"),
            braille("30°15′20″"),
        )
    }

    // ------------------------------------------------------------------ 汉字下标（220 之后补）

    /** 汉字交给假的翻译服务：每字一方 ⠭，方便把结构（下标指示、收尾）单独看清楚。 */
    private val hanzi = ChineseBrailleProvider { text -> "⠭".repeat(text.length) }

    private fun chineseBraille(source: String): String =
        MathBraille.encode(source, 6, hanzi).unicode

    @Test
    fun `汉字紧跟在字母后面就是下标`() {
        // F 大写号+⠋、下标指示 ⠡、汉字（假翻译 ⠭）、脚本收尾 ⠱。
        assertEquals("⠠⠋⠡⠭⠱", chineseBraille("F浮"))
        assertEquals("⠠⠧⠡⠭⠱", chineseBraille("V排"))
        assertEquals("⠰⠓⠡⠭⠱", chineseBraille("h深"))
    }

    @Test
    fun `一个字母带多个汉字下标算一段`() {
        assertEquals("⠠⠋⠡⠭⠭⠱", chineseBraille("F浮力"))
    }

    @Test
    fun `汉字下标与数字标记混排`() {
        // m=ρV：ρ 走小写希腊前缀 ⠨，V 走大写前缀 ⠠。
        assertEquals("⠰⠍⠀⠶⠨⠗⠠⠧", chineseBraille("m=ρV"))
        assertEquals("⠨⠗⠡⠭⠱⠰⠛⠠⠧⠡⠭⠱", chineseBraille("ρ液gV排"))
    }

    @Test
    fun `没有中文翻译服务时汉字下标给出可读原因`() {
        val error = assertThrows(IllegalArgumentException::class.java) { braille("F浮") }
        assertTrue(error.message!!.contains("需要中文翻译服务"))
    }

    // ------------------------------------------------------------------ 立方根 / 上划线 / 电荷（221 之后补）

    @Test
    fun `立方根与 MathML 入口同一结果`() {
        // 八年级「立方根」：⠩ 根号开、次数 3、⠱、被开方数、⠹ 收。
        assertEquals("⠩⠼⠉⠱⠼⠓⠹", braille("∛8"))
        assertEquals(
            braille("<math><mroot><mn>8</mn><mn>3</mn></mroot></math>"),
            braille("∛8"),
        )
        // 括号里是复合表达式，括号照旧保留（与 √ 同一条路）。
        assertEquals("⠩⠼⠉⠱⠣⠰⠁⠀⠖⠰⠃⠜⠹", braille("∛(a+b)"))
    }

    @Test
    fun `平均数上划线`() {
        // 参考实现：x̄ → ⠰⠭⠘⠒（上划线 ⠘ + 单横 ⠒）。
        assertEquals("⠰⠭⠘⠒", braille("x\u0304"))
        assertEquals("⠰⠽⠘⠒", braille("y\u0304"))
        assertEquals(
            braille("<math><mover><mi>x</mi><mo>\u00AF</mo></mover></math>"),
            braille("x\u0304"),
        )
    }

    @Test
    fun `离子电荷上标带正负号`() {
        // Unicode 上下标折成普通字符后与手打写法逐字一致：SO₄²⁻ = SO42-，Na⁺ = Na+。
        // 化学通道：带电物种逐元素 ⠠，电荷 ⠨ + 数字号 + 符号。
        assertEquals("⠠⠎⠠⠕⠲⠨⠼⠃⠤", braille("SO₄²⁻"))
        assertEquals(braille("SO42-"), braille("SO₄²⁻"))
        assertEquals("⠠⠝⠁⠨⠖", braille("Na⁺"))
        assertEquals(braille("Na+"), braille("Na⁺"))
        assertEquals(braille("Cl-"), braille("Cl⁻"))
        // 负指数不算化学式（没有元素符号），仍走数学通道的上标写法。
        assertEquals("⠼⠁⠚⠌⠣⠤⠼⠉⠜⠱", braille("10⁻³"))
    }

    @Test
    fun `单字符上下标按既有结构展开`() {
        // 上标字母：aⁿ·aᵐ 读作 a 的 n 次方，乘 点，a 的 m 次方
        assertEquals("⠰⠁⠌⠝⠱⠄⠰⠁⠌⠍⠱", braille("aⁿ·aᵐ"))
        // 下标数字：x₁ 与手打 x_1 同口径（下标指示 + 低位数字）
        assertEquals(braille("x_1"), braille("x₁"))
        assertEquals("⠰⠭⠡⠂", braille("x₁"))
        // 连写的下标数字只发一个下标指示：x₁₂ 是下标 12，不是下标 1 再下标 2
        assertEquals("⠰⠭⠡⠂⠆", braille("x₁₂"))
        // 化学式里的下标数字走化学通道：低位数字、不带下标指示
        assertEquals("⠸⠓⠆⠕", braille("H₂O"))
    }

    // ------------------------------------------------------------------ 大括号方程组 / 不等式组

    @Test
    fun `大括号里用分号分行就是方程组`() {
        val mathml = "<math><mrow><mo>{</mo><mtable>" +
            "<mtr><mtd><mi>x</mi><mo>+</mo><mi>y</mi><mo>=</mo><mn>5</mn></mtd></mtr>" +
            "<mtr><mtd><mi>x</mi><mo>-</mo><mi>y</mi><mo>=</mo><mn>1</mn></mtd></mtr>" +
            "</mtable></mrow></math>"
        // 行前缀：⠎ 首行、⠣ 末行，每行后一个空方。
        assertEquals(braille(mathml), braille("{x+y=5; x-y=1}"))
        assertEquals(
            "⠀⠎⠇⠣⠎⠀⠰⠭⠀⠖⠰⠽⠀⠶⠼⠑⠀⠣⠀⠰⠭⠀⠤⠰⠽⠀⠶⠼⠁⠀",
            braille("{x+y=5; x-y=1}"),
        )
    }

    @Test
    fun `不等式组与单式子大括号`() {
        assertEquals(
            "⠀⠎⠇⠣⠎⠀⠰⠭⠀⠕⠀⠼⠁⠀⠣⠀⠰⠭⠀⠪⠀⠼⠉⠀",
            braille("{x>1; x<3}"),
        )
        // 没有分号还是普通花括号
        assertEquals("⠪⠰⠁⠀⠖⠰⠃⠕", braille("{a+b}"))
    }

    // ------------------------------------------------------------------ 与参考实现对齐的两处口径

    @Test
    fun `单行 mtable 按普通花括号出方`() {
        val oneRow = "<math><mrow><mo>{</mo><mtable>" +
            "<mtr><mtd><mi>x</mi><mo>+</mo><mi>y</mi><mo>=</mo><mn>5</mn></mtd></mtr>" +
            "</mtable></mrow></math>"
        assertEquals("⠪⠰⠭⠀⠖⠰⠽⠀⠶⠼⠑⠕", braille(oneRow))
    }

    @Test
    fun `矩阵每个单元各自带数字符号`() {
        val matrix = "<math><mrow><mo>(</mo><mtable>" +
            "<mtr><mtd><mn>1</mn></mtd><mtd><mn>2</mn></mtd></mtr>" +
            "<mtr><mtd><mn>3</mn></mtd><mtd><mn>4</mn></mtd></mtr>" +
            "</mtable><mo>)</mo></mrow></math>"
        // 与 Brailix 实跑逐方一致：⠼⠃、⠼⠙ 各自重发数字符号。
        assertEquals("⠀⠣⠼⠁⠀⠼⠃⠜⠀⠣⠼⠉⠀⠼⠙⠜⠀", braille(matrix))
    }

    // ------------------------------------------------------------------ 区间写法

    @Test
    fun `区间允许两端口径不同`() {
        // 参考实现（Brailix cn_current）实跑逐方一致。
        assertEquals("⠷⠼⠁⠐⠀⠼⠃⠜", braille("[1,2)"))
        assertEquals("⠣⠼⠁⠐⠀⠼⠃⠾", braille("(1,2]"))
        assertEquals("⠣⠼⠁⠐⠀⠖⠼⠿⠜", braille("(1,+∞)"))
        assertEquals("⠷⠤⠼⠉⠐⠀⠼⠑⠾", braille("[-3,5]"))
        // 闭区间仍是普通方括号，不受影响。
        assertEquals("⠷⠰⠭⠀⠖⠼⠁⠾", braille("[x+1]"))
    }

    // ------------------------------------------------------------------ 线性矩阵入口

    @Test
    fun `方括号里用分号分行就是矩阵`() {
        // 参考实现实跑：⠀⠷⠼⠁⠀⠼⠃⠾⠀⠷⠼⠉⠀⠼⠙⠾⠀
        assertEquals(
            "⠀⠷⠼⠁⠀⠼⠃⠾⠀⠷⠼⠉⠀⠼⠙⠾⠀",
            braille("[1,2;3,4]"),
        )
        assertEquals(
            "⠀⠷⠰⠁⠀⠰⠃⠾⠀⠷⠰⠉⠀⠰⠙⠾⠀",
            braille("[a,b;c,d]"),
        )
        // 展示布局：每行矩阵单独成行。
        assertEquals(
            "⠀⠷⠼⠁⠀⠼⠃⠾\n⠷⠼⠉⠀⠼⠙⠾⠀",
            MathBraille.encode("[1,2;3,4]", 6, null, block = true).unicode,
        )
    }

    // ------------------------------------------------------------------ 展示布局：方程组/矩阵每行成行

    @Test
    fun `展示布局下方程组每个方程单独成行`() {
        val linear = "{x+y=5; x-y=1}"
        // 内联口径不变：仍是空方分隔的一行。
        assertEquals(
            "⠀⠎⠇⠣⠎⠀⠰⠭⠀⠖⠰⠽⠀⠶⠼⠑⠀⠣⠀⠰⠭⠀⠤⠰⠽⠀⠶⠼⠁⠀",
            braille(linear),
        )
        val block = MathBraille.encode(linear, 6, null, block = true)
        assertEquals(
            "⠀⠎⠇⠣⠎⠀⠰⠭⠀⠖⠰⠽⠀⠶⠼⠑\n⠣⠀⠰⠭⠀⠤⠰⠽⠀⠶⠼⠁⠀",
            block.unicode,
        )
        // 换行不是点位：cells 数量 = 可视方数，换行处不占方。
        assertEquals(block.unicode.count { it != '\n' }, block.cells.size)
    }

    @Test
    fun `展示布局下矩阵每行单独成行且行首重发数字符号`() {
        // 线性矩阵入口（`[1,2;3,4]`）另有专门用例，这里用 MathML 验展示布局本身。
        val matrix = "<math><mrow><mo>(</mo><mtable>" +
            "<mtr><mtd><mn>1</mn></mtd><mtd><mn>2</mn></mtd></mtr>" +
            "<mtr><mtd><mn>3</mn></mtd><mtd><mn>4</mn></mtd></mtr>" +
            "</mtable><mo>)</mo></mrow></math>"
        val block = MathBraille.encode(matrix, 6, null, block = true)
        assertEquals("⠀⠣⠼⠁⠀⠼⠃⠜\n⠣⠼⠉⠀⠼⠙⠜⠀", block.unicode)
        assertEquals(block.unicode.count { it != '\n' }, block.cells.size)
    }

    // ------------------------------------------------------------------ 线性入口：集合/逻辑/前缀符号

    @Test
    fun `集合与逻辑符号在线性写法里直接出方`() {
        // 2026-12-13：这些字符表里本来有点位，入口不认就会整串报「无法识别的字符」。
        assertEquals("⠰⠭⠘⠪⠠⠁", braille("x∉A"))
        assertEquals("⠠⠁⠀⠯⠀⠠⠃", braille("A⊂B"))
        assertEquals("⠠⠁⠀⠯⠶⠠⠃", braille("A⊆B"))
        assertEquals("⠠⠁⠀⠶⠈⠴", braille("A=∅"))
        assertEquals("⠰⠁⠀⠶⠰⠃⠀⠶⠜⠰⠃⠀⠶⠰⠁", braille("a=b⇒b=a"))
        assertEquals("⠰⠁⠀⠣⠶⠜⠰⠃", braille("a⇔b"))
        assertEquals("⠰⠁⠀⠰⠶⠰⠃", braille("a≡b"))
        assertEquals("⠰⠽⠀⠒⠶⠰⠭", braille("y∝x"))
    }

    @Test
    fun `前缀符号不需要左操作数`() {
        assertEquals("⠖⠤⠼⠉", braille("±3"))
        assertEquals("⠡⠁⠰⠁⠀⠶⠰⠃", braille("∵a=b"))
        assertEquals("⠌⠄⠰⠁⠀⠶⠰⠉", braille("∴a=c"))
        assertEquals("⠫⠄⠰⠭", braille("∀x"))
        assertEquals("⠫⠢⠰⠭", braille("∃x"))
        assertEquals("⠸⠏⠰⠁⠡⠊⠱", braille("∏a_i"))
        assertEquals("⠮⠰⠋⠣⠰⠭⠜⠰⠙⠭", braille("∫f(x)dx"))
    }

    @Test
    fun `形状类符号当因子前缀`() {
        assertEquals("⠫⠶⠠⠁⠃⠉⠙", braille("□ABCD"))
        assertEquals("⠫⠂⠠⠕", braille("○O"))
    }

    @Test
    fun `四次根与千分号`() {
        // 四次根复用 mroot（次数 4），千分号按后置符号收尾，都不另造点位。
        assertEquals("⠩⠼⠙⠱⠼⠁⠋⠹", braille("∜16"))
        assertEquals("⠼⠑⠼⠚⠴⠴", braille("5‰"))
    }
}
