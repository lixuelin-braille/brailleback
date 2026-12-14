/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 工具 Tab 的目录契约（纯 JVM，无 Android 依赖）：
 *
 * 1. [ToolboxTool] 恰好九条，顺序固定为「拍照识字 → 盲汉翻译 → 盲文格式转换 → BRF 拆分 → 点位查字 →
 *    图片转点显 → 数理化翻译 → 乐谱翻译 → 触觉图导出」，这是读屏用户的常用顺序，不许按字母或笔画重排；
 * 2. 九条分别映射到九个功能页，映射写在 [HomeContainerActivity.openTool] 的
 *    when 分支里——这一层没有任何编译期约束，把 STRIP 与 MATH 对调照样能编译通过，
 *    后果是用户点「图片转点显」进了数理化页，所以用文本断言把这几对钉死；
 * 3. [HomeTab] 的序号固定为 READING、SETTINGS、TOOLBOX——TOOLBOX 必须追加在末尾。
 *    `fromOrdinal` 按序号还原 Tab，一旦有人把 TOOLBOX 插到中间，老用户进程恢复
 *    就会静默落到错的 Tab，所以这条不变量必须由单测钉死；
 * 4. 默认 Tab 仍是设置（用户 2026-11-26 要求进主屏落设置）；
 * 5. `fromOrdinal` 对合法序号正确、越界回落到默认 Tab；
 * 6. 工具页文案中英双侧齐全——缺中文时 Android 会静默回落到英文，
 *    盲人用户会听到 "Tools / Toolbox"，而测试全绿，所以这一条必须显式守。
 */

package com.linxi.brailleback.compose

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ToolboxCatalogTest {

    /** 源码文件按 cwd 可能在模块目录、也可能在仓库根的三种情况兜底查找。 */
    private fun projectFile(path: String): File {
        val candidates = listOf(File(path), File("..", path), File("../..", path))
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 $path（cwd=${System.getProperty("user.dir")}）")
    }

    private fun text(path: String) = projectFile(path).readText()

    private val base = "brailleback/"

    @Test
    fun `工具清单恰好九项且顺序固定`() {
        assertEquals(
            "工具清单只能有这几个入口",
            listOf(
                ToolboxTool.OCR,
                ToolboxTool.TRANSLATE,
                ToolboxTool.CONVERT,
                ToolboxTool.BRF_SPLIT,
                ToolboxTool.DOTS,
                ToolboxTool.STRIP,
                ToolboxTool.MATH,
                ToolboxTool.MUSIC,
                ToolboxTool.EXPORT,
            ),
            ToolboxTool.entries.toList(),
        )
    }

    @Test
    fun `主屏 Tab 顺序固定为阅读 设置 工具`() {
        assertEquals(
            "TOOLBOX 必须追加在枚举末尾；插到中间会改掉已有 Tab 的 ordinal，" +
                "进程恢复时按序号还原就会落到错的 Tab",
            listOf(HomeTab.READING, HomeTab.SETTINGS, HomeTab.TOOLBOX),
            HomeTab.entries.toList(),
        )
    }

    @Test
    fun `默认 Tab 仍是设置`() {
        assertEquals("进入主屏仍默认落到设置档", HomeTab.SETTINGS, HomeTab.DEFAULT)
    }

    @Test
    fun `按序号还原 Tab 且越界回落默认`() {
        assertEquals(HomeTab.READING, HomeTab.fromOrdinal(0))
        assertEquals(HomeTab.SETTINGS, HomeTab.fromOrdinal(1))
        assertEquals(HomeTab.TOOLBOX, HomeTab.fromOrdinal(2))

        // 越界（旧版本多存了一位、或存量脏数据）一律回落默认，不抛异常。
        assertEquals(HomeTab.DEFAULT, HomeTab.fromOrdinal(3))
        assertEquals(HomeTab.DEFAULT, HomeTab.fromOrdinal(-1))
    }

    // ------------------------------------------------- 枚举 → Activity 映射

    @Test
    fun `九个工具各自映射到对应功能页`() {
        // 这层映射写在 when 的主干上（没有查表、没有反射），所以按顺序逐条对文本。
        val activity = text(base + "src/main/java/com/linxi/brailleback/HomeContainerActivity.kt")
        val expected = listOf(
            "ToolboxTool.OCR -> OcrCaptureActivity::class.java",
            "ToolboxTool.TRANSLATE -> TranslateActivity::class.java",
            "ToolboxTool.CONVERT -> ConvertActivity::class.java",
            "ToolboxTool.BRF_SPLIT -> BrfSplitActivity::class.java",
            "ToolboxTool.DOTS -> DotQueryActivity::class.java",
            "ToolboxTool.STRIP -> TactileStripActivity::class.java",
            "ToolboxTool.MATH -> MathBrailleActivity::class.java",
            "ToolboxTool.MUSIC -> MusicTranslateActivity::class.java",
            "ToolboxTool.EXPORT -> TactileExportActivity::class.java",
        )
        expected.forEach { branch ->
            assertTrue("工具映射缺失或写错：$branch", activity.contains(branch))
        }
        // 九条必须是同一个 when 里连续的分支，中间不许插跳转以外的逻辑。
        // 允许缩进与换行符差异（CRLF/LF），但顺序与相邻关系必须原样。
        assertTrue(
            "九条映射必须是同一段连续 when 分支，顺序与工具清单一致",
            Regex(
                """ToolboxTool\.OCR -> OcrCaptureActivity::class\.java\s+"""
                    + """ToolboxTool\.TRANSLATE -> TranslateActivity::class\.java\s+"""
                    + """ToolboxTool\.CONVERT -> ConvertActivity::class\.java\s+"""
                    + """ToolboxTool\.BRF_SPLIT -> BrfSplitActivity::class\.java\s+"""
                    + """ToolboxTool\.DOTS -> DotQueryActivity::class\.java\s+"""
                    + """ToolboxTool\.STRIP -> TactileStripActivity::class\.java\s+"""
                    + """ToolboxTool\.MATH -> MathBrailleActivity::class\.java\s+"""
                    + """ToolboxTool\.MUSIC -> MusicTranslateActivity::class\.java\s+"""
                    + """ToolboxTool\.EXPORT -> TactileExportActivity::class\.java"""
            ).containsMatchIn(activity),
        )
    }

    // ------------------------------------------------------------ 文案护栏

    @Test
    fun `工具箱文案中英双侧齐全且英文不含中文`() {
        val english = text(base + "src/main/res/values/strings.xml") +
            text(base + "src/main/res/values/strings_ocr.xml") +
            text(base + "src/main/res/values/strings_translate.xml") +
            text(base + "src/main/res/values/strings_convert.xml") +
            text(base + "src/main/res/values/strings_brf_split.xml") +
            text(base + "src/main/res/values/strings_dots.xml") +
            text(base + "src/main/res/values/strings_music_help.xml")
        val chinese = text(base + "src/main/res/values-zh-rCN/strings.xml") +
            text(base + "src/main/res/values-zh-rCN/strings_ocr.xml") +
            text(base + "src/main/res/values-zh-rCN/strings_translate.xml") +
            text(base + "src/main/res/values-zh-rCN/strings_convert.xml") +
            text(base + "src/main/res/values-zh-rCN/strings_brf_split.xml") +
            text(base + "src/main/res/values-zh-rCN/strings_dots.xml") +
            text(base + "src/main/res/values-zh-rCN/strings_music_help.xml")
        listOf(
            "home_tab_toolbox_title",
            "toolbox_title",
            "toolbox_open_hint",
            "toolbox_ocr_summary",
            "toolbox_translate_summary",
            "toolbox_convert_summary",
            "toolbox_brf_split_summary",
            "toolbox_dots_summary",
            "toolbox_strip_summary",
            "toolbox_math_summary",
            "toolbox_music_summary",
            "toolbox_export_summary",
            "translate_title",
            "convert_title",
            "brf_split_title",
            "dots_title",
            "music_title",
        ).forEach { name ->
            val pattern = """<string name="$name">""".toRegex()
            // 缺中文不会报错，Android 会静默回落英文：读屏用户听到 "Toolbox"，
            // 所以这里对「中文缺失」和「英文缺失」一视同仁地判失败。
            assertTrue("英文缺少 $name", pattern.containsMatchIn(english))
            assertTrue("中文缺少 $name（缺了会静默回落英文）", pattern.containsMatchIn(chinese))

            val enValue = Regex("""<string name="$name">([^<]*)</string>""")
                .find(english)?.groupValues?.get(1).orEmpty()
            assertFalse(
                "英文 $name 不得混入中文：$enValue",
                enValue.contains(Regex("[\u4e00-\u9fff]")),
            )
        }
    }

    // ------------------------------------------------------- 列表整体铺出

    /**
     * 文本护栏，不是行为测试：只能挡住字面调用 `isEnabled(`，挡不住
     * `filter { it != EXPORT }`、`take(2)`、`if (BuildConfig.X)` 这类写法。
     * 「是否真的少了一行」靠下面的 entries.size 兜底，两者合起来才有点分量。
     */
    @Test
    fun toolboxSourceHasNoExperimentGateByTextSearch() {
        val screen = text(base + "src/main/java/com/linxi/brailleback/compose/ToolboxScreen.kt")
        assertEquals(
            "工具清单必须恰好铺出九条，少一条读屏用户不会得到任何解释",
            9,
            ToolboxTool.entries.size,
        )
        assertEquals(
            "工具 Tab 不得按实验开关过滤行（文本护栏）",
            false,
            screen.contains("isEnabled("),
        )
        assertTrue(
            "九条工具必须整体铺出",
            screen.contains("ToolboxTool.entries.forEach"),
        )
    }
}
