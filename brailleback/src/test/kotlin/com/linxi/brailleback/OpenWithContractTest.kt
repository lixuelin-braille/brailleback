/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 外部打开（P1-2）契约：清单入口挂在已导出的主屏、mime 不通吃、
 * 阅读器仍不导出、新文案中英双侧齐全并紧跟既有不支持格式文案。
 *
 * 纯 JVM 单测读不到资源，直接对 Manifest / 文案 / 源码做文本断言。
 */

package com.linxi.brailleback

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenWithContractTest {

    private fun projectFile(path: String): File {
        val candidates = listOf(File(path), File("..", path), File("../..", path))
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 $path（cwd=${System.getProperty("user.dir")}）")
    }

    private fun text(path: String) = projectFile(path).readText()

    private val base = "brailleback/src/main/"
    private val manifest by lazy { text(base + "AndroidManifest.xml") }
    private val stringsEn by lazy { text(base + "res/values/strings.xml") }
    private val stringsZh by lazy { text(base + "res/values-zh-rCN/strings.xml") }
    private val homeActivity by lazy {
        text(base + "java/com/linxi/brailleback/HomeContainerActivity.kt")
    }
    private val intake by lazy {
        text(base + "java/com/linxi/brailleback/OpenWithIntake.kt")
    }

    /**
     * 取某个 activity 声明的完整 XML 片段。
     *
     * 同一个类名可能先以属性形式出现（如 `android:settingsActivity`），
     * 所以必须找「前面最近的 <activity 且中间没有别的结束标签」那一次。
     */
    private fun activityBlock(name: String): String {
        val needle = "android:name=\"$name\""
        var from = 0
        while (true) {
            val at = manifest.indexOf(needle, from)
            assertTrue("清单里找不到 $name 的 activity 声明", at >= 0)
            val open = manifest.lastIndexOf("<activity", at)
            if (open >= 0 && !manifest.substring(open, at).contains("</")) {
                val gt = manifest.indexOf('>', at)
                assertTrue("$name 声明没有闭合", gt > 0)
                val end = if (manifest[gt - 1] == '/') {
                    gt + 1
                } else {
                    manifest.indexOf("</activity>", at) + "</activity>".length
                }
                return manifest.substring(open, end)
            }
            from = at + needle.length
        }
    }

    // ------------------------------------------------------------ 清单

    @Test
    fun viewAndSendFiltersLiveOnExportedHome() {
        val block = activityBlock(".HomeContainerActivity")
        assertTrue("主屏必须继续 exported=true", block.contains("android:exported=\"true\""))
        assertTrue("缺少 ACTION_VIEW", block.contains("android.intent.action.VIEW"))
        assertTrue("缺少 ACTION_SEND", block.contains("android.intent.action.SEND"))
        assertTrue("缺少 content scheme", block.contains("android:scheme=\"content\""))
        assertTrue("缺少 file scheme", block.contains("android:scheme=\"file\""))
        assertTrue("缺少 DEFAULT 类别", block.contains("android.intent.category.DEFAULT"))
    }

    @Test
    fun readerStaysNotExported() {
        val block = activityBlock(".BrailleReaderActivity")
        assertTrue("阅读器必须保持 exported=false", block.contains("android:exported=\"false\""))
        assertFalse("阅读器不得挂 intent-filter", block.contains("<intent-filter>"))
    }

    @Test
    fun mimeFilterNeverSwallowsEverything() {
        val block = activityBlock(".HomeContainerActivity")
        assertFalse("外部打开不能用 */* 抢走别的应用", block.contains("\"*/*\""))
        assertTrue("至少要收纯文本", block.contains("android:mimeType=\"text/plain\""))
        assertTrue(
            "微信的未知类型是 octet-stream",
            block.contains("android:mimeType=\"application/octet-stream\""),
        )
        assertTrue("至少要收 EPUB", block.contains("android:mimeType=\"application/epub+zip\""))
    }

    // ------------------------------------------------------------ 文案

    @Test
    fun stringsExistInBothLocalesRightAfterUnsupportedFormat() {
        val anchorEn = "name=\"braille_reader_unsupported_format\""
        val anchorZh = "<string name=\"braille_reader_unsupported_format\""
        for ((label, source, anchor) in listOf(
            Triple("values", stringsEn, anchorEn),
            Triple("values-zh-rCN", stringsZh, anchorZh),
        )) {
            val from = source.indexOf(anchor)
            assertTrue("$label 缺少锚点 $anchor", from >= 0)
            val tail = source.substring(from)
            for (key in listOf(
                "open_with_unnamed", "open_with_no_file", "open_with_failed",
                "open_with_save_title", "open_with_save_message",
                "open_with_save_confirm", "open_with_save_cancel",
                "open_with_saved", "open_with_save_failed",
            )) {
                assertTrue("$label 缺少 $key", tail.contains("name=\"$key\""))
            }
            // 顺序：新键紧跟锚点，避免与并行分支的插入位置冲突。
            val firstKey = tail.indexOf("name=\"open_with_unnamed\"")
            val secondKey = tail.indexOf("name=\"braille_reader_page\"")
            assertTrue("$label 的 open_with_ 键必须在既有文案之后", firstKey >= 0)
            assertTrue(
                "$label 的 open_with_ 键必须插在锚点与 braille_reader_page 之间",
                secondKey < 0 || firstKey < secondKey,
            )
        }
    }

    @Test
    fun chineseStringsAreChinese() {
        for (key in listOf(
            "open_with_unnamed", "open_with_no_file", "open_with_failed",
            "open_with_save_title", "open_with_save_message",
            "open_with_save_confirm", "open_with_save_cancel",
            "open_with_saved", "open_with_save_failed",
        )) {
            val start = stringsZh.indexOf("name=\"$key\"")
            assertTrue("中文缺少 $key", start >= 0)
            val line = stringsZh.substring(start).lineSequence().first()
            assertTrue("$key 的中文文案里没有汉字", Regex("[\\u4e00-\\u9fff]").containsMatchIn(line))
        }
    }

    // ------------------------------------------------------------ 接线与安全

    @Test
    fun homeHandsFilesToReaderThroughExistingPath() {
        assertTrue("主屏未接入外部打开解析", homeActivity.contains("OpenWithIntake.parse"))
        assertTrue("主屏未转交文件", homeActivity.contains("OpenWithIntake.open"))
        assertTrue("缺少 onNewIntent（singleTop 复用）", homeActivity.contains("override fun onNewIntent"))
        // 走统一阅读器路由，不另拼偏好键；暂存期间不直接入架，退出确认后才写书架。
        assertTrue("未走统一阅读器路由", intake.contains("BookshelfController.readerIntent("))
        assertFalse("暂存期间不得直接入架", intake.contains("BookshelfActivity.recordRecent("))
        assertFalse("禁止自己拼书架偏好", intake.contains("PREFS_NAME"))
    }

    @Test
    fun externalFilesAreStagedPrivatelyUntilConfirmed() {
        assertTrue("外部文件必须先复制到应用私有暂存目录",
            intake.contains("ExternalFileStore.copyToPending("))
        assertFalse("不得把外部临时 URI 直接记进书架",
            intake.contains("BookshelfActivity.recordRecent(activity, file.uri.toString()"))
        assertTrue("阅读器必须知道自己打开的是待确认暂存书",
            intake.contains("EXTRA_PENDING_EXTERNAL_SAVE"))
        val paths = text(base + "res/xml/file_paths.xml")
        assertTrue("FileProvider 必须暴露暂存目录",
            paths.contains("path=\"open-with-pending/\""))
        assertTrue("FileProvider 必须暴露长期保存目录",
            paths.contains("path=\"open-with/\""))
    }

    @Test
    fun exitAsksToSaveAndOnlySaveAddsToShelf() {
        val reader = text(base + "java/com/linxi/brailleback/BrailleReaderActivity.kt")
        assertTrue("阅读器要识别待保存标记", reader.contains("EXTRA_PENDING_EXTERNAL_SAVE"))
        assertTrue("返回要拦下来问保存", reader.contains("onBackPressedDispatcher.addCallback"))
        assertTrue("保存时把暂存文件移入长期目录",
            reader.contains("ExternalFileStore.promotePending("))
        assertTrue("取消时删掉暂存副本",
            reader.contains("ExternalFileStore.discardPending("))
        assertTrue("确认保存才写书架",
            reader.contains("BookshelfActivity.recordRecent(this, permanentUri.toString(), name)"))
        assertTrue("保存/取消后把自家主屏一并收掉，回到来源应用",
            reader.contains("finishAffinity()"))
        val loader = text(base + "java/com/linxi/brailleback/ReaderFileLoader.kt")
        assertTrue("自动入架处必须避开待确认暂存书",
            loader.contains("if (!mPendingExternalSave)"))
        val progress = text(base + "java/com/linxi/brailleback/ReaderProgressStore.kt")
        assertTrue("保存后要把暂存进度迁到长期 URI",
            progress.contains("fun BrailleReaderActivity.migrateProgressKeys"))
        assertTrue("取消后要清掉暂存进度",
            progress.contains("fun BrailleReaderActivity.clearProgressKeys"))
        assertTrue("取消后不再回写进度",
            progress.contains("if (mSkipProgressSave) return"))
    }

    @Test
    fun securityOnlyGrantsRead() {
        assertTrue("未持久化读权限", intake.contains("takePersistableUriPermission"))
        assertTrue("必须只申请读权限",
            intake.contains("FLAG_GRANT_READ_URI_PERMISSION"))
        assertFalse("不得申请写权限",
            intake.contains("FLAG_GRANT_WRITE_URI_PERMISSION"))
        // 只放行 content:// 与 file://，不接受任意 scheme。
        assertTrue(intake.contains("ContentResolver.SCHEME_CONTENT"))
        assertTrue(intake.contains("ContentResolver.SCHEME_FILE"))
        assertFalse("不得做路径拼接", intake.contains("java.io.File"))
    }

    @Test
    fun unsupportedFormatReusesExistingMessage() {
        assertTrue(
            "不支持格式必须复用既有文案",
            intake.contains("R.string.braille_reader_unsupported_format"),
        )
        assertTrue("缺少失败兜底提示", intake.contains("R.string.open_with_failed"))
    }
}
