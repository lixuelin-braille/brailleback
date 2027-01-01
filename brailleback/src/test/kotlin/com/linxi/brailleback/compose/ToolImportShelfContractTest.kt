/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 静态契约：工具导入（数理化 / 乐谱 / 其他盲文）先入架，再统一走 BrailleReaderActivity
 * 书籍阅读页；书架各打开入口按保存的 BookKind 路由；不维护第二套阅读界面。
 *
 * 与既有合同测试同一套「读源码钉写法」：纯 JVM，不起 Activity、不读资源。
 */

package com.linxi.brailleback.compose

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ToolImportShelfContractTest {

    private fun repoRoot(): File =
        listOf(File("."), File(".."), File("../.."))
            .first { File(it, "settings.gradle").isFile }

    private fun mainRoot(): File = File(repoRoot(), "brailleback/src/main/java/com/linxi/brailleback")

    private fun read(rel: String): String = File(mainRoot(), rel).readText()

    @Test
    fun `数理化工具导入先入架再走统一阅读器`() {
        val math = read("math/MathBrailleActivity.kt")

        val saveIdx = math.indexOf("BookshelfController.saveToolImport(this, uri, BookKind.MATH)")
        val openIdx = math.indexOf("BookshelfController.readerIntent(this, uri, BookKind.MATH)")
        assertTrue("导入回调先 saveToolImport 记 MATH", saveIdx > 0)
        assertTrue("再走统一 readerIntent", openIdx > 0)
        assertTrue("先入架、后启动阅读器", saveIdx < openIdx)
        assertTrue("不自己手拼 BrailleReaderActivity Intent",
            !math.contains("Intent(this, BrailleReaderActivity"))
        assertTrue("不新增第二套阅读 Activity",
            !math.contains("BrailleReader2Activity"))
    }

    @Test
    fun `乐谱工具导入先入架再走统一阅读器`() {
        val music = read("help/MusicTranslateActivity.kt")

        val saveIdx = music.indexOf("BookshelfController.saveToolImport(this, uri, BookKind.MUSIC)")
        val openIdx = music.indexOf("BookshelfController.readerIntent(this, uri, BookKind.MUSIC)")
        assertTrue("导入回调先 saveToolImport 记 MUSIC", saveIdx > 0)
        assertTrue("再走统一 readerIntent", openIdx > 0)
        assertTrue("先入架、后启动阅读器", saveIdx < openIdx)
        assertTrue("不自己手拼 BrailleReaderActivity Intent",
            !music.contains("Intent(this, BrailleReaderActivity"))
    }

    @Test
    fun `书架打开按保存类型路由`() {
        val ctrl = read("compose/BookshelfController.kt")

        assertTrue("openInReader 接 kind 并委派 readerIntent",
            ctrl.contains("private fun openInReader(uri: Uri, kind: BookKind? = null)") &&
                ctrl.contains("readerIntent(activity, uri, kind)"))

        // 三个入口都把条目类型带过去，避免 MATH/MUSIC 被当普通文档走错通道。
        listOf("onOpen", "onMenuOpen", "onMenuReocr").forEach { name ->
            val idx = ctrl.indexOf("override fun $name(")
            assertTrue("$name 入口存在", idx > 0)
            assertTrue("$name 传 entry.info?.kind",
                ctrl.indexOf("entry.info?.kind", idx) > idx)
        }
    }

    @Test
    fun `阅读通道常量只在 BrailleReaderActivity 定义`() {
        val declaring = mainRoot().walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { f ->
                f.readText().contains("const val EXTRA_MATH_DOC") ||
                    f.readText().contains("const val EXTRA_MUSIC_DOC")
            }
            .map { it.name }
            .toList()

        assertEquals(
            "只有书籍阅读页声明数理化 / 乐谱通道 extra，没有第二套阅读界面",
            listOf("BrailleReaderActivity.kt"),
            declaring,
        )
    }

    @Test
    fun `外部打开先暂存确认保存并走统一路由`() {
        val intake = read("OpenWithIntake.kt")

        assertTrue("先复制到暂存区",
            intake.contains("ExternalFileStore.copyToPending("))
        assertTrue("标记退出前确认保存",
            intake.contains("EXTRA_PENDING_EXTERNAL_SAVE"))
        assertTrue("走统一 readerIntent",
            intake.contains("BookshelfController.readerIntent("))
        assertTrue("暂存期间不直接入架",
            !intake.contains("BookshelfActivity.recordRecent("))
        assertTrue("不直接读书架偏好", !intake.contains("PREFS_NAME"))
    }
}
