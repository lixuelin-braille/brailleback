package com.linxi.brailleback.math

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 高中常见写法的回归锁定（2026-12-13）。
 *
 * 这 15 条是先把结果跑出来再写死断言的「测得值」，作用不是审美，而是防回退：
 * 高中教材里最常出现的三角、导数、极限、数列、向量、复数、概率、立体几何、
 * 对数、绝对值不等式、集合各一条，任何一条开始抛异常或点位变化都会在这里报。
 *
 * 前一轮探针实测 15 条有 4 条整行失败（导数撇号、下标字母 ₙ、向量箭头），
 * 已通过 MathSymbolAliases 的入口同义展开补齐，详见 docs/236。
 */
class HighSchoolCoverageTest {

    private fun b(s: String): String = MathBraille.encode(s).unicode

    // —— 三角 ——
    @Test fun 同角关系上标平方() =
        assertEquals("⠫⠎⠌⠆⠰⠭⠀⠖⠫⠉⠌⠆⠰⠭⠀⠶⠼⠁", b("sin²x+cos²x=1"))

    @Test fun 正弦型函数() =
        assertEquals("⠰⠽⠀⠶⠠⠁⠰⠎⠊⠝⠣⠨⠺⠰⠭⠀⠖⠨⠋⠜", b("y=Asin(ωx+φ)"))

    @Test fun 商数关系() =
        assertEquals("⠫⠞⠨⠁⠀⠶⠫⠎⠨⠁⠳⠫⠉⠨⠁", b("tanα=sinα/cosα"))

    // —— 导数与极限 ——
    @Test fun 导数撇号() =
        assertEquals("⠰⠋⠨⠔⠣⠰⠭⠜⠀⠶⠼⠉⠰⠭⠌⠆⠀⠖⠼⠃⠰⠭", b("f'(x)=3x²+2x"))

    @Test fun 排版单引号撇号() =
        assertEquals("⠰⠋⠨⠔⠣⠰⠭⠜", b("f\u2019(x)"))

    @Test fun 极限与箭头() =
        assertEquals("⠫⠇⠍⠣⠰⠭⠀⠒⠕⠼⠚⠜⠫⠎⠰⠭⠳⠰⠭⠀⠶⠼⠁", b("lim(x→0)sinx/x=1"))

    // —— 数列：单字符下标字母 ——
    @Test fun 通项下标字母n() =
        assertEquals("⠰⠁⠡⠝⠱⠀⠶⠰⠁⠡⠂⠀⠖⠣⠰⠝⠀⠤⠼⠁⠜⠰⠙", b("aₙ=a₁+(n-1)d"))

    @Test fun 前n项和() =
        assertEquals("⠠⠎⠡⠰⠝⠱⠀⠶⠆⠰⠝⠣⠰⠁⠡⠂⠀⠖⠰⠁⠡⠝⠱⠜⠀⠳⠼⠃⠰", b("Sₙ=n(a₁+aₙ)/2"))

    @Test fun 多种下标字母() =
        assertEquals(
            "⠰⠁⠡⠝⠱⠀⠖⠰⠁⠡⠅⠱⠀⠖⠰⠁⠡⠍⠱⠀⠖⠰⠁⠡⠊⠱⠀⠖⠰⠁⠡⠗⠱",
            b("a\u2099+a\u2096+a\u2098+a\u1D62+a\u1D63"),
        )

    // —— 向量：组合箭头无点位，按参考实现口径丢弃，只保留字母 ——
    @Test fun 向量箭头丢弃不报错() =
        assertEquals("⠰⠁⠀⠖⠰⠃", b("a\u20D7+b\u20D7"))

    @Test fun 向量点乘与模() =
        assertEquals("⠰⠁⠄⠰⠃⠀⠶⠸⠰⠁⠸⠸⠰⠃⠸⠫⠉⠨⠹", b("a⃗·b⃗=|a||b|cosθ"))

    @Test fun 向量坐标() =
        assertEquals("⠠⠁⠃⠀⠶⠣⠼⠁⠐⠀⠼⠃⠜", b("AB=(1,2)"))

    // —— 复数、概率、立体、对数、不等式、集合 ——
    @Test fun 复数模() =
        assertEquals("⠰⠵⠀⠶⠰⠁⠀⠖⠰⠃⠊⠐⠀⠸⠰⠵⠸⠶⠩⠱⠣⠰⠁⠌⠆⠀⠖⠰⠃⠌⠆⠜⠹", b("z=a+bi，|z|=√(a²+b²)"))

    @Test fun 概率加法公式() =
        assertEquals(
            "⠠⠏⠣⠠⠁⠀⠰⠴⠠⠃⠜⠀⠶⠠⠏⠣⠠⠁⠜⠀⠖⠠⠏⠣⠠⠃⠜⠀⠤⠠⠏⠣⠠⠁⠃⠜",
            b("P(A∪B)=P(A)+P(B)-P(AB)"),
        )

    @Test fun 体积公式() =
        assertEquals("⠠⠧⠀⠶⠼⠁⠒⠠⠎⠰⠓", b("V=1/3Sh"))

    @Test fun 对数() =
        assertEquals("⠫⠇⠡⠆⠦⠀⠶⠼⠉⠐⠀⠫⠇⠝⠰⠑⠀⠶⠼⠁", b("log₂8=3，lne=1"))

    @Test fun 绝对值不等式() =
        assertEquals("⠸⠰⠭⠀⠤⠼⠁⠸⠪⠀⠼⠃", b("|x-1|<2"))

    @Test fun 集合描述法() =
        assertEquals("⠪⠰⠭⠸⠰⠭⠌⠆⠀⠤⠼⠉⠰⠭⠀⠖⠼⠃⠀⠕⠀⠼⠚⠕", b("{x|x²-3x+2>0}"))

    // —— 组合弧：Word 公式里的「弧」编码，改写为弧号前置 ——
    @Test fun 组合鱼叉变弧号() =
        assertEquals("⠫⠥⠠⠁⠃", b("AB\u20D6"))

    @Test fun 组合上拱变弧号() =
        assertEquals("⠫⠥⠠⠁⠃", b("AB\u0346"))

    @Test fun 弧号已在前面时不重复() =
        assertEquals("⠫⠥⠠⠁⠃", b("\u20D6AB"))
}
