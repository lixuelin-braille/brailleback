/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 「覆盖策略」的源码契约（纯 JVM，读源码与字符串资源）。
 *
 * 缺陷一：确认与播报都对，产物却是 `书.brf (1)` 副本、原文件没被替换。
 *   根因两层——`createDocument` 遇同名不覆盖（provider 自动改名），且
 *   有一处写盘调用点漏传了覆盖参数。现在所有写盘都收在 `SafDocuments.openWrite`，
 *   分卷写盘也走它，所以「哪条路径不认覆盖」不再可能只错一条。
 * 缺陷二：确认按钮字面量出现 `%1$d`，因为 `getString(id)` 没带参数。
 *
 * 这两类错误单测里跑不出来（都要 SAF 真写盘），所以退一步用源码契约钉住。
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
    private val saf =
        "src/main/java/com/linxi/brailleback/batch/SafDocuments.kt"

    @Test
    fun `每条写盘路径都把覆盖开关传到了同一个开流函数`() {
        val src = text(base + runner)
        // 三条路径：原文件另存（流式复制）/ 汉字稿与不分页格式（writeAll）/ BRF 分卷。
        // 少传一个，那条路径的「覆盖」就会退化成新建副本——上一版正是漏了一条。
        assertTrue(
            "原文件另存必须把覆盖开关带进 okWwrite",
            src.contains("openWrite(tree, fileName, job.format.mime, job.overwriteExisting)"),
        )
        assertTrue(
            "整份写必须把覆盖开关带进去",
            src.contains("openWrite(tree, fileName, mime, overwrite)"),
        )
        assertTrue(
            "分卷写盘必须按 job.overwriteExisting 开流",
            src.contains("open = { name -> openWrite(tree, name, job.format.mime, job.overwriteExisting) }"),
        )
        assertTrue("批量导出必须走原子写（临时文档写完后改名）",
            src.contains("SafDocuments.openWriteAtomic(context, tree, fileName, mime, overwrite)"))
        assertTrue("临时文档后缀固定为 .part",
            text(base + saf).contains("val tempName = \"\$fileName.part\""))
        assertTrue("写完临时文档后用 renameDocument 提交正式文件名",
            text(base + saf).contains("DocumentsContract.renameDocument(resolver, tempDoc, fileName)"))
        assertTrue("写流失败/异常时不能把半成品改名成正式文件",
            text(base + saf).contains("if (failed) {"))

        assertTrue("覆盖开关来自批次参数，不能写成常量 true",
            src.contains("val overwriteExisting: Boolean = false"))
    }

    @Test
    fun `覆盖是就地截断重写而不是再建一个文件`() {
        val src = text(base + saf)
        assertTrue("必须按显示名找已有文档", src.contains("fun findDocument("))
        assertTrue("找到后要用截断模式重写，否则内容会变长或被追加", src.contains("\"wt\""))
        assertTrue("找不到同名文档时仍要能新建（首导路径不能坏）",
            src.contains("DocumentsContract.createDocument("))
        // 覆盖开关必须体现为「先找再截断」这一分支，而不是永远新建。
        assertTrue(src.contains("val existing = if (overwrite) findDocument("))
    }

    @Test
    fun `覆盖确认按钮带参数不会漏出占位符`() {
        val src = text(base + activity)
        assertTrue("按钮文案必须带数字参数",
            src.contains("R.string.batch_export_overwrite_do, conflicts.size"))
        assertTrue("确认正文必须带数量与文件名两个参数",
            src.contains("R.string.batch_export_overwrite_confirm,"))
        listOf(
            "src/main/res/values-zh-rCN/strings.xml",
            "src/main/res/values/strings.xml",
        ).forEach { res ->
            val xml = text(base + res)
            assertTrue("$res 缺 batch_export_overwrite_do",
                xml.contains("name=\"batch_export_overwrite_do\""))
            assertTrue("$res 缺 batch_export_overwrite_confirm",
                xml.contains("name=\"batch_export_overwrite_confirm\""))
        }
        assertTrue("中文文案必须含占位符，界面才有的可填",
            text(base + "src/main/res/values-zh-rCN/strings.xml")
                .contains("%1" + '$' + "d 个文件会被替换"))
    }

    @Test
    fun `覆盖确认整批只问一次且只在确认后才生效`() {
        val src = text(base + activity)
        assertTrue("只有 onConfirmOverwrite 这一批才置 overwrite = true",
            src.contains("buildJob(translator, overwrite = true, policy = DuplicatePolicy.OVERWRITE)")
                || src.contains("buildJob(translator, overwrite = policy == DuplicatePolicy.OVERWRITE"))
        // 冲突清单只在批前算一次：跑批循环里再算一次就会变成每本弹一次。
        // 只数调用点（`askOverwrite(planned, conflicts)`），不要把函数定义算进去。
        assertEquals("覆盖确认只能出现一次（批前），实际出现多次",
            1, Regex("""askOverwrite\(planned, conflicts\)""").findAll(src).count())
    }
}