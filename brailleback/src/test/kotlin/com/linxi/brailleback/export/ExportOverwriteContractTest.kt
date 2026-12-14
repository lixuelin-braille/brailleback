/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 「覆盖策略」两个实测缺陷的锁定测试（纯 JVM，读源码与字符串资源）：
 *
 * 缺陷一：确认与播报都对，产物却是 `书.brf (1)` 副本、原文件没被替换。
 *   根因两层——`createDocument` 遇同名不覆盖（provider 自动改名），且
 *   `write()` 的三处调用点里 `encodeText()` 漏传了覆盖参数，覆盖分支压根没进。
 * 缺陷二：确认按钮字面量出现 `%1$d`，因为 `getString(id)` 没带参数。
 *
 * 这两类错误单测里跑不出来（都要 SAF 真写盘），所以退一步用源码契约钉住：
 * 只要哪天又漏传参数、又把 `wt` 截断写去掉、又不给按钮补参，这里立刻红。
 */

package com.linxi.brailleback.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ExportOverwriteContractTest {

    private val base = "brailleback/"

    private fun projectFile(path: String): File = listOf(
        File(path), File("..", path), File("../..", path),
    ).firstOrNull { it.isFile }
        ?: error("找不到 $path（cwd=${System.getProperty("user.dir")}）")

    private fun text(path: String) = projectFile(path).readText()

    private val runner =
        "src/main/java/com/linxi/brailleback/batch/BatchExportRunner.kt"
    private val activity =
        "src/main/java/com/linxi/brailleback/batch/BatchExportActivity.kt"

    @Test
    fun `三处写盘调用点都传了覆盖开关`() {
        val src = text(base + runner)
        // write(...) 有三个调用点：原文件另存 / 汉字版 / BRF·BRL·盲文 txt。
        // 少传一个，那条路径的「覆盖」就会退化成新建副本——上一版正是漏了第三条。
        val calls = Regex(
            """write\(tree, fileName, job\.format\.mime, \w+, bookName,\s*job\.overwriteExisting""",
        ).findAll(src).count()
        assertEquals("三处调用点必须都带 job.overwriteExisting，实际 $calls 处", 3, calls)
    }

    @Test
    fun `覆盖是就地截断重写而不是再建一个文件`() {
        val src = text(base + runner)
        assertTrue("必须按显示名找已有文档", src.contains("private fun findDocument(tree: Uri, fileName: String)"))
        assertTrue(
            "找到后要用截断模式重写，否则内容会变长或被追加",
            src.contains("\"wt\""),
        )
        assertTrue(
            "找不到同名文档时仍要能新建（首导路径不能坏）",
            src.contains("DocumentsContract.createDocument("),
        )
        assertTrue(
            "覆盖开关来自批次参数，不能写成常量 true",
            src.contains("val overwriteExisting: Boolean = false"),
        )
    }

    @Test
    fun `覆盖确认按钮带参数不会漏出占位符`() {
        val src = text(base + activity)
        assertTrue(
            "按钮文案必须带数字参数",
            src.contains("R.string.batch_export_overwrite_do, conflicts.size"),
        )
        assertTrue(
            "确认正文必须带数量与文件名两个参数",
            src.contains("R.string.batch_export_overwrite_confirm,"),
        )
        // 字符串资源里这两个键都必须是带参格式串（否则 getString(id, n) 会崩）。
        listOf(
            "src/main/res/values-zh-rCN/strings.xml",
            "src/main/res/values/strings.xml",
        ).forEach { res ->
            val xml = text(base + res)
            assertTrue("$res 缺 batch_export_overwrite_do", xml.contains("name=\"batch_export_overwrite_do\""))
            assertTrue("$res 缺 batch_export_overwrite_confirm", xml.contains("name=\"batch_export_overwrite_confirm\""))
        }
        assertTrue(
            "中文文案必须含占位符，界面才有的可填",
            text(base + "src/main/res/values-zh-rCN/strings.xml")
                .contains("%1" + '$' + "d 个文件会被替换"),
        )
    }

    @Test
    fun `覆盖只在用户点过继续覆盖之后才生效`() {
        val src = text(base + activity)
        assertTrue(
            "只有 onConfirmOverwrite 这一批才置 overwrite = true",
            src.contains("buildJob(translator, overwrite = true)"),
        )
        val starts = Regex("""buildJob\(translator\)""").findAll(src).count()
        assertTrue("首批（没有冲突或非覆盖策略）不能带覆盖开关", starts >= 1)
    }
}