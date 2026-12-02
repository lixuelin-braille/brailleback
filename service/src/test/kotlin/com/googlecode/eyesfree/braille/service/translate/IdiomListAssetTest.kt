package com.googlecode.eyesfree.braille.service.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.io.FileInputStream

/**
 * 成语表（assets/idioms.txt，4~9 字）接入后的实际效果。
 *
 * 两类断言缺一不可：
 * - 成语必须整体连写（含被阳光分写库拆开、被四字 2+2 规则拆开的、5~9 字长成语）；
 * - 「长得像四字词但其实是短语」的必须仍按 2+2 分写——否则这张表就是用一个
 *   新错误换掉旧错误。
 */
class IdiomListAssetTest {

    companion object {
        private var segmenter: BrailleSegmenter? = null
        private var idiomFile: File? = null

        fun locate(name: String): File? {
            val candidates = listOf(
                "assets/$name",
                "service/src/main/assets/$name",
                "../service/src/main/assets/$name",
                "src/main/assets/$name"
            )
            for (c in candidates) {
                val f = File(c)
                if (f.isFile) {
                    return f
                }
            }
            return null
        }

        @BeforeClass
        @JvmStatic
        fun setUp() {
            val dictFile = locate("jiebadt.txt")
            val splitFile = locate("sunshine_split.txt")
            val connectFile = locate("segment_connect.txt")
            idiomFile = locate("idioms.txt")
            assertTrue("jiebadt.txt 必须存在", dictFile != null)
            assertTrue("sunshine_split.txt 必须存在", splitFile != null)
            assertTrue("segment_connect.txt 必须存在", connectFile != null)
            assertTrue("idioms.txt 必须存在", idiomFile != null)

            val dict = JiebaDict()
            FileInputStream(dictFile!!).use { dict.init(it) }
            val s = BrailleSegmenter(dict)
            FileInputStream(splitFile!!).use { s.loadSplitDict(it) }
            FileInputStream(connectFile!!).use { s.loadConnectExtra(it) }
            FileInputStream(idiomFile!!).use { s.loadIdioms(it) }
            segmenter = s
        }
    }

    private fun seg(text: String): String = segmenter!!.segment(text).text

    @Test
    fun idiomsAreLinked() {
        // 审计（docs/149）里这 6 条原本是 2+2 分写：2+2 规则不认识「这是成语」
        for (w in listOf("雨后春笋", "四面八方", "一丝不苟", "塞翁失马", "叶公好龙", "一举成名")) {
            assertEquals("「$w」应整体连写", w, seg(w))
        }
        // 这条原本在分写库里被拆成「昙花 一现」
        assertEquals("昙花一现", seg("昙花一现"))
    }

    @Test
    fun idiomOverridesSunshineSplitDict() {
        // 顾影自怜在 sunshine_split.txt 里是「顾影 自怜」，成语必须压过它
        assertEquals("顾影自怜", seg("顾影自怜"))
    }

    @Test
    fun longIdiomsAreLinked() {
        // 5~9 字长成语（docs/150 遗留的 843 条中除 3 字残条外全收）必须整体连写。
        for (w in listOf(
            "一去不复返",
            "一物降一物",
            "多一事不如少一事",
            "巧妇难为无米之炊",
            "一文钱难倒英雄汉",
            "做一天和尚撞一天钟",
            "搬起石头打自己的脚",
        )) {
            assertEquals("「$w」应整体连写", w, seg(w))
        }
    }

    @Test
    fun longestIdiomWins() {
        // 「青出于蓝」既是四字成语、也在连写词表里：命中四字后不能停，
        // 必须继续吃到成语表里的 9 字。
        assertEquals("青出于蓝而胜于蓝", seg("青出于蓝而胜于蓝"))
        // 句中同样按最长命中，不吃掉前后文。
        val text = seg("他这真是巧妇难为无米之炊的本事")
        assertTrue("长成语应整体连写：$text", text.contains("巧妇难为无米之炊"))
        assertTrue("前后词界仍在：$text", text.contains(" "))
    }

    @Test
    fun idiomIsLinkedInsideSentence() {
        val text = seg("这件事如雨后春笋般冒出来")
        assertTrue("句中成语应连写：$text", text.contains("雨后春笋"))
        assertTrue("句中断词仍要有空格：$text", text.contains(" "))
    }

    @Test
    fun phraseNoiseStillSplits() {
        // 这些词也带 jieba 的 i（成语）标签，但两半都是常用双字词，属短语。
        // 用成语词典而非标签，就是为了让它们保持 2+2。
        assertEquals("一切 顺利", seg("一切顺利"))
        assertEquals("继续 发扬", seg("继续发扬"))
        assertEquals("始终 认为", seg("始终认为"))
        // 非成语的四字词同样不受影响
        assertEquals("一元 方程", seg("一元方程"))
        assertEquals("生产 关系", seg("生产关系"))
    }

    @Test
    fun assetIsWellFormed() {
        val lines = idiomFile!!.readLines(Charsets.UTF_8)
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
        assertTrue("条目数应 >= 30000，实际 ${lines.size}", lines.size >= 30000)
        assertTrue("不得有重复词面", lines.toSet().size == lines.size)
        for (w in lines) {
            assertTrue(
                "只允许 4~9 字纯汉字: $w",
                w.length in 4..9 && w.all { it in '\u4E00'..'\u9FFF' }
            )
        }
    }

    @Test
    fun serviceLoadsIdiomAssetAtStartup() {
        // 词表不加载就等于没实现，钉住调用点。
        val candidates = listOf(
            File("src/com/googlecode/eyesfree/braille/service/translate/TranslatorService.kt"),
            File("../service/src/main/java/com/googlecode/eyesfree/braille/service/translate/TranslatorService.kt"),
            File("service/src/main/java/com/googlecode/eyesfree/braille/service/translate/TranslatorService.kt")
        )
        val file = candidates.firstOrNull { it.isFile }
        assertTrue("TranslatorService.kt 应可定位", file != null)
        val text = file!!.readText(Charsets.UTF_8)
        assertTrue("启动时必须打开 idioms.txt", text.contains("idioms.txt"))
        assertTrue("必须调用 loadIdioms", text.contains("loadIdioms"))
    }
}
