/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 「打开软件时进入哪个页面」契约：
 *
 * 1. 默认仍是设置页，保持升级前行为；想跟随上次的人要自己选「记住上次」。
 * 2. 四个选项的固定落点与存储值必须一一对应，存字符串不存 ordinal。
 * 3. 未知 / 空存储值一律回落默认，不能让脏数据把用户送到奇怪页面。
 * 4. 宿主必须真的读这两个偏好，并在用户手动切 Tab 时写「上次 Tab」。
 */

package com.linxi.brailleback.compose

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeStartTabContractTest {

    private fun projectFile(path: String): File {
        val candidates = listOf(File(path), File("..", path), File("../..", path))
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 $path（cwd=${System.getProperty("user.dir")}）")
    }

    private fun text(path: String) = projectFile(path).readText()

    private val base = "brailleback/"

    @Test
    fun `默认仍是设置页`() {
        assertEquals(HomeStartTab.SETTINGS, HomeStartTab.DEFAULT)
        assertEquals(HomeTab.SETTINGS, HomeStartTab.DEFAULT.fixedTab)
    }

    @Test
    fun `四个选项固定落点正确`() {
        assertNull("记住上次必须由宿主读最后 Tab，不能是固定落点", HomeStartTab.LAST.fixedTab)
        assertEquals(HomeTab.READING, HomeStartTab.READING.fixedTab)
        assertEquals(HomeTab.SETTINGS, HomeStartTab.SETTINGS.fixedTab)
        assertEquals(HomeTab.TOOLBOX, HomeStartTab.TOOLBOX.fixedTab)
    }

    @Test
    fun `存储值稳定且未知值回落默认`() {
        assertEquals("last", HomeStartTab.LAST.storageValue)
        assertEquals("reading", HomeStartTab.READING.storageValue)
        assertEquals("settings", HomeStartTab.SETTINGS.storageValue)
        assertEquals("toolbox", HomeStartTab.TOOLBOX.storageValue)

        assertEquals(HomeStartTab.READING, HomeStartTab.fromStorage("reading"))
        assertEquals(HomeStartTab.TOOLBOX, HomeStartTab.fromStorage("toolbox"))
        assertEquals(HomeStartTab.DEFAULT, HomeStartTab.fromStorage(null))
        assertEquals(HomeStartTab.DEFAULT, HomeStartTab.fromStorage(""))
        assertEquals(HomeStartTab.DEFAULT, HomeStartTab.fromStorage("unknown"))
    }

    @Test
    fun `上次 Tab 存储值稳定且未知值回落默认`() {
        assertEquals("reading", HomeTab.READING.storageValue)
        assertEquals("settings", HomeTab.SETTINGS.storageValue)
        assertEquals("toolbox", HomeTab.TOOLBOX.storageValue)

        assertEquals(HomeTab.READING, HomeTab.fromStorage("reading"))
        assertEquals(HomeTab.TOOLBOX, HomeTab.fromStorage("toolbox"))
        assertEquals(HomeTab.DEFAULT, HomeTab.fromStorage(null))
        assertEquals(HomeTab.DEFAULT, HomeTab.fromStorage("unknown"))
    }

    @Test
    fun `宿主读写启动页偏好在手动切 Tab 时记住上次`() {
        val activity = text(base + "src/main/java/com/linxi/brailleback/HomeContainerActivity.kt")
        assertTrue(
            "必须读启动页偏好",
            activity.contains("HomeStartTab.fromStorage(") &&
                activity.contains("PREF_HOME_START_TAB"),
        )
        assertTrue(
            "必须读上次 Tab 偏好",
            activity.contains("HomeTab.fromStorage(") &&
                activity.contains("PREF_HOME_LAST_TAB"),
        )
        assertTrue(
            "必须把最后 Tab 写给「记住上次」",
            activity.contains("putString(PREF_HOME_LAST_TAB, tab.storageValue)"),
        )
        assertTrue(
            "设置行的启动页动作必须弹选择框，不能跳错页",
            activity.contains("HomeAction.StartTab -> showStartTabDialog = true"),
        )
    }
}
