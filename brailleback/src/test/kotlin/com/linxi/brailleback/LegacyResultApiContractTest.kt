/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 结果回传 API 的静态契约。
 *
 * 为什么固化：`onActivityResult` / `onRequestPermissionsResult` 是已弃用的旧路径，
 * 请求码散在各文件的常量里，新增一处忘加分支就会静默丢结果——对读屏用户来说，
 * 「点导入没反应」比崩溃更难排查，因为没有任何提示。改成 Activity Result API 后
 * 每个 launcher 的回调与调用点写在一起，不存在漏分支。
 *
 * 同时锁住三件容易被改回去的事：
 * 1. 文件选择必须走系统文档契约（`OpenDocument` / `OpenMultipleDocuments`），
 *    手写 Intent 容易丢掉 CATEGORY_OPENABLE；
 * 2. `takePersistableUriPermission` 必须保留，否则下次启动续读会失败；
 * 3. 三个原 `android.app.Activity` 子类必须换成能承载 launcher 的基类。
 */
class LegacyResultApiContractTest {

    private fun projectFile(path: String): File {
        val candidates = listOf(File(path), File("..", path), File("../..", path))
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 $path（cwd=${System.getProperty("user.dir")}）")
    }

    /** 目录版本：cwd 是模块目录（brailleback/），仓库根要往上找一层。 */
    private fun projectDir(path: String): File {
        val candidates = listOf(File(path), File("..", path), File("../..", path))
        return candidates.firstOrNull { it.isDirectory }
            ?: error("找不到目录 $path（cwd=${System.getProperty("user.dir")}）")
    }

    private fun source(relative: String) =
        projectFile("brailleback/src/main/java/com/linxi/brailleback/$relative").readText()

    private fun sources(): List<File> =
        projectDir("brailleback/src/main/java").walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .toList()

    /** 旧 API 的特征串。大小写敏感：`StartActivityForResult` 契约不算命中。 */
    private val legacyPatterns = listOf(
        "startActivityForResult(",
        "onActivityResult(",
        "onRequestPermissionsResult(",
        "requestPermissions(",
    )

    @Test
    fun `源码里不再出现旧的结果回传 API`() {
        val hits = sources().flatMap { file ->
            val text = file.readText()
            legacyPatterns.filter { text.contains(it) }
                .map { pattern -> "${file.name} 里还有 $pattern" }
        }
        assertTrue("仍在使用旧结果 API：$hits", hits.isEmpty())
    }

    @Test
    fun `六个界面各自注册了 launcher`() {
        val files = listOf(
            // 书架 launcher 随控制器迁到 BookshelfController（Activity 是薄壳）。
            // 阅读器不再自带「打开书籍」入口，只能从书架/最近打开进，故不注册 launcher。
            "compose/BookshelfController.kt",
            "IMESetupWizardActivity.kt",
            // 主屏宿主已迁到 HomeContainerActivity；SettingsActivity 是转跳别名。
            "HomeContainerActivity.kt",
            "compose/DeviceConnectionComposeActivity.kt",
            "compose/StabilityComposeActivity.kt",
        )
        val missing = files.filter { !source(it).contains("registerForActivityResult") }
        assertTrue("这些文件没有注册 launcher：$missing", missing.isEmpty())
    }

    @Test
    fun `文件选择走系统文档契约且保留持久化权限`() {
        // 只保留书架侧的选择器：阅读器已按用户要求去掉「打开书籍」按钮，
        // 入口统一为书架，避免同一功能两套入口两套权限处理。
        listOf("compose/BookshelfController.kt").forEach { name ->
            val text = source(name)
            assertTrue("$name 未使用系统文档契约",
                text.contains("ActivityResultContracts.OpenMultipleDocuments()") ||
                    text.contains("ActivityResultContracts.OpenDocument()"))
            // 不限 MIME：.bdo/.bdoc/.brf 没有标准类型，用 */* 才能在文件管理器里选中。
            assertTrue("$name 丢失了 */* 选择范围",
                text.contains("arrayOf(\"*/*\")"))
            // 没有这条，书架里记录的书下次启动读不了。
            assertTrue("$name 丢失了持久化读权限",
                text.contains("takePersistableUriPermission"))
        }
        val reader = source("BrailleReaderActivity.kt")
        // 阅读器不许再当「打开书籍」的第二个入口；唯一允许的选择器是
        // 授权失效后的「重新选这本书」（reopenLauncher + askForFileAgain），
        // 它只在读文件被系统拒绝时被调用。
        val hasPicker = reader.contains("ActivityResultContracts.OpenDocument()")
        assertTrue("阅读器自带的选择器只应为授权恢复服务",
            !hasPicker || (reader.contains("internal val reopenLauncher") &&
                reader.contains("fun askForFileAgain()")))
        val readerScreen = source("compose/BrailleReaderScreen.kt")
        assertTrue("阅读界面不该再有「打开」按钮",
            !readerScreen.contains("labels.open"))
    }

    @Test
    fun `书架导入支持一次多选`() {
        val text = source("compose/BookshelfController.kt")
        // 单选改多选是 2026-12-12 的需求：资料一多，一本一本导点得手酸。
        // 改回 OpenDocument 就会退回一次一本，且不会有人立刻发现。
        assertTrue("书架导入丢了多选",
            text.contains("ActivityResultContracts.OpenMultipleDocuments()"))
        // 多选之后必须逐本入架并汇总；只取第一个 uri 是最常见的写错方式。
        // UI-02 起逐本入架搬进后台协程，计划逻辑收进 planBatchImport（倒序插首位保序）。
        assertTrue("多选结果没有逐本入架",
            text.contains("BatchImports.tally") && text.contains("planBatchImport(") &&
                text.contains("wanted.reversed()"))
    }

    @Test
    fun `三个旧基类界面已换成可承载 launcher 的基类`() {
        val expected = listOf(
            "BrailleReaderActivity.kt" to "class BrailleReaderActivity : ComponentActivity()",
            "BookshelfActivity.kt" to "class BookshelfActivity : ComponentActivity()",
            "IMESetupWizardActivity.kt" to "class IMESetupWizardActivity : ComponentActivity()",
        )
        val wrong = expected.filter { (name, signature) -> !source(name).contains(signature) }
        assertTrue("基类仍是 android.app.Activity：$wrong", wrong.isEmpty())
    }
}
