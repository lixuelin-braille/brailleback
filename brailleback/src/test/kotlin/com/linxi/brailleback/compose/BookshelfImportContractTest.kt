/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * UI-02 静态契约：多选导入的 SAF 查询、元数据读取、偏好批量读写必须落在后台调度，
 * 主线程只做列表刷新与播报；重复点击要有并发护栏。
 *
 * 与 CoroutineScopeContractTest 同一套「读源码钉写法」的约束，防止以后把重活挪回主线程。
 */

package com.linxi.brailleback.compose

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BookshelfImportContractTest {

    private fun repoRoot(): File =
        listOf(File("."), File(".."), File("../.."))
            .first { File(it, "settings.gradle").isFile }

    private fun source(): String = File(
        repoRoot(),
        "brailleback/src/main/java/com/linxi/brailleback/compose/BookshelfController.kt",
    ).readText()

    @Test
    fun `导入协程挂生命周期作用域且后台调度可注入`() {
        val text = source()
        assertTrue("默认作用域挂宿主 lifecycleScope，页面销毁自动取消",
            text.contains("scope: CoroutineScope = activity.lifecycleScope"))
        assertTrue("后台调度参数可注入（测试换 TestDispatcher）",
            text.contains("backgroundDispatcher: CoroutineDispatcher = Dispatchers.IO"))
        assertTrue("SAF / 偏好重活包在 withContext(backgroundDispatcher)",
            text.contains("withContext(backgroundDispatcher)"))
    }

    @Test
    fun `偏好读写与权限持久化都在后台块内`() {
        val text = source()
        val ioStart = text.indexOf("withContext(backgroundDispatcher)")
        val resume = text.indexOf("ensureActive()", ioStart)
        assertTrue("后台块存在", ioStart > 0)
        assertTrue("回主线程前先 ensureActive", resume > ioStart)
        val existingRead = text.indexOf("loadBooks()", ioStart)
        val prefsWrite = text.indexOf("saveBooks(plan.first)", ioStart)
        val persist = text.indexOf("persistPermission(uri)", ioStart)
        assertTrue("后台块内读一次现有书架", ioStart < existingRead)
        assertTrue("后台块内一次性写回书架", existingRead < prefsWrite)
        assertTrue("偏好写回在回主线程之前", prefsWrite < resume)
        assertTrue("权限持久化在后台块内", ioStart < persist && persist < resume)
    }

    @Test
    fun `回主线程后只刷新列表与播报汇总`() {
        val text = source()
        val resume = text.indexOf("ensureActive()")
        assertTrue("回主线程后刷新列表",
            text.indexOf("refreshList()", resume) > resume)
        assertTrue("回主线程后播报汇总",
            text.indexOf("announceBatch(importSummary", resume) > resume)
    }

    @Test
    fun `重复点击有并发护栏`() {
        val text = source()
        assertTrue("上一批未落定时忽略第二次选择",
            text.contains("importJob?.isActive == true"))
    }
}
