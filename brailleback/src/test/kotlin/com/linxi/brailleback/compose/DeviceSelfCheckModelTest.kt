/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 「设备与稳定性自检」合并契约（纯 JVM）：
 *
 * 1. 合并后三组固定为「无障碍与连接 / 自启动与后台 / 省电」，项数 2 / 3 / 1——合并前两页
 *    的内容一项都不能少；
 * 2. 去重：同一个项（尤其「电池优化与权限」）全表只出现一次，重复直接抛错；
 * 3. 状态必须念成结论：已开启 / 未开启 / 需手动，不用勾、不用图标；
 * 4. 旧两条的 key 与旧标题文案零残留，避免搜索或引导指向已删除的入口。
 */

package com.linxi.brailleback.compose

import com.linxi.brailleback.onboarding.SelfCheckStatus
import com.linxi.brailleback.onboarding.ServiceCause
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DeviceSelfCheckModelTest {

    private fun projectFile(path: String): File {
        val candidates = listOf(File(path), File("..", path), File("../..", path))
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 $path（cwd=${System.getProperty("user.dir")}）")
    }

    private fun text(path: String) = projectFile(path).readText()

    private val base = "brailleback/"

    private fun rows(): List<DeviceCheckRow> = listOf(
        row(DeviceCheckId.ACCESSIBILITY, "无障碍服务", DeviceCheckStatus.OFF, "去无障碍设置启用"),
        row(DeviceCheckId.USB_LINK, "USB 与点显连接", DeviceCheckStatus.MANUAL, "插上点显器再检测"),
        row(DeviceCheckId.AUTO_START, "自启动", DeviceCheckStatus.ON, "在厂商自启动列表里允许"),
        row(DeviceCheckId.VENDOR_BACKGROUND, "厂商后台限制", DeviceCheckStatus.OFF, "应用详情里设为不限制"),
        row(DeviceCheckId.VENDOR_STEPS, "厂商独有步骤", DeviceCheckStatus.MANUAL, "加锁并允许 OTG"),
        row(DeviceCheckId.BATTERY_PERMISSION, "电池优化与权限", DeviceCheckStatus.OFF, "唯一入口"),
    )

    private fun row(id: DeviceCheckId, name: String, status: DeviceCheckStatus, fix: String) =
        DeviceCheckRow(id = id, name = name, status = status, fix = fix)

    @Test
    fun `合并后是三组且项数不变`() {
        val groups = DeviceSelfCheckModel.groups(rows())
        assertEquals(
            listOf(
                DeviceSelfCheckModel.GROUP_LINK,
                DeviceSelfCheckModel.GROUP_BOOT,
                DeviceSelfCheckModel.GROUP_POWER,
            ),
            groups.map { it.label },
        )
        assertEquals("无障碍与连接：无障碍服务 + USB/点显", 2, groups[0].rows.size)
        assertEquals("自启动与后台：自启动 + 后台限制 + 厂商独有步骤", 3, groups[1].rows.size)
        assertEquals("省电：只剩电池优化与权限这一行", 1, groups[2].rows.size)
        // 合并前两页的六项内容一项不少。
        assertEquals(6, groups.sumOf { it.rows.size })
    }

    @Test
    fun `电池优化与权限全表只有一处`() {
        val groups = DeviceSelfCheckModel.groups(rows())
        val batteryRows = groups.flatMap { it.rows }.filter { it.id == DeviceCheckId.BATTERY_PERMISSION }
        assertEquals("电池优化与权限必须是唯一入口", 1, batteryRows.size)
        assertEquals(DeviceSelfCheckModel.GROUP_POWER, groups.last().label)
        assertEquals(DeviceCheckId.BATTERY_PERMISSION, groups.last().rows.single().id)
    }

    @Test
    fun `重复项与缺项都必须报错`() {
        val duplicated = rows() + row(DeviceCheckId.BATTERY_PERMISSION, "电池", DeviceCheckStatus.ON, "x")
        assertThrowsIllegalArgument { DeviceSelfCheckModel.groups(duplicated) }

        val missing = rows().filterNot { it.id == DeviceCheckId.VENDOR_STEPS }
        assertThrowsIllegalArgument { DeviceSelfCheckModel.groups(missing) }
    }

    private fun assertThrowsIllegalArgument(block: () -> Unit) {
        var caught = false
        try {
            block()
        } catch (e: IllegalArgumentException) {
            caught = true
        }
        assertTrue("应当抛 IllegalArgumentException", caught)
    }

    @Test
    fun `状态文案是三档结论`() {
        assertEquals("已开启", DeviceSelfCheckModel.statusText(DeviceCheckStatus.ON))
        assertEquals("未开启", DeviceSelfCheckModel.statusText(DeviceCheckStatus.OFF))
        assertEquals("需手动", DeviceSelfCheckModel.statusText(DeviceCheckStatus.MANUAL))
    }

    @Test
    fun `取最差状态`() {
        assertEquals(
            DeviceCheckStatus.OFF,
            DeviceSelfCheckModel.worst(DeviceCheckStatus.ON, DeviceCheckStatus.OFF),
        )
        assertEquals(
            DeviceCheckStatus.MANUAL,
            DeviceSelfCheckModel.worst(DeviceCheckStatus.ON, DeviceCheckStatus.MANUAL),
        )
        assertEquals(
            DeviceCheckStatus.ON,
            DeviceSelfCheckModel.worst(DeviceCheckStatus.ON, DeviceCheckStatus.ON),
        )
    }

    @Test
    fun `引擎状态映射到页面三档`() {
        assertEquals(DeviceCheckStatus.ON, DeviceSelfCheckModel.mapEngineStatus(SelfCheckStatus.OK))
        assertEquals(DeviceCheckStatus.OFF, DeviceSelfCheckModel.mapEngineStatus(SelfCheckStatus.NEED_ACTION))
        assertEquals(DeviceCheckStatus.MANUAL, DeviceSelfCheckModel.mapEngineStatus(SelfCheckStatus.UNKNOWN))
    }

    @Test
    fun `服务四因映射到修法分支`() {
        assertEquals(
            ServiceFixTag.DEFAULT,
            DeviceSelfCheckModel.serviceFixTag(ServiceCause.NEVER_ENABLED),
        )
        assertEquals(
            ServiceFixTag.RESTRICTED,
            DeviceSelfCheckModel.serviceFixTag(ServiceCause.RESTRICTED_SETTINGS),
        )
        assertEquals(
            ServiceFixTag.CLEANED,
            DeviceSelfCheckModel.serviceFixTag(ServiceCause.CLEANED_BY_SYSTEM),
        )
        assertEquals(
            ServiceFixTag.UNKNOWN,
            DeviceSelfCheckModel.serviceFixTag(ServiceCause.AAPM_SUSPECTED),
        )
        assertEquals(
            ServiceFixTag.UNKNOWN,
            DeviceSelfCheckModel.serviceFixTag(ServiceCause.UNKNOWN),
        )
    }

    @Test
    fun `每行读项名当前状态与怎么修`() {
        val row = row(DeviceCheckId.ACCESSIBILITY, "无障碍服务", DeviceCheckStatus.OFF, "去无障碍设置启用")
        assertEquals("无障碍服务，当前状态 未开启，去无障碍设置启用", row.readText)
    }

    // ------------------------------------------------------------ 零残留

    @Test
    fun `旧两条的 key 与旧标题零残留`() {
        val catalog = text(base + "src/main/java/com/linxi/brailleback/compose/SettingsHomeCatalog.kt")
        assertFalse("旧 key 还在：category_stability", catalog.contains("category_stability"))
        assertFalse(
            "旧 key 还在：selfcheck_device_permission",
            catalog.contains("selfcheck_device_permission"),
        )
        assertTrue("合并入口必须存在", catalog.contains("\"device_selfcheck\""))
        assertEquals(
            "设置目录里只能有一条自检入口",
            1,
            Regex("""key = "device_selfcheck"""").findAll(catalog).count(),
        )

        val strings = text(base + "src/main/res/values/strings.xml") +
            text(base + "src/main/res/values-zh-rCN/strings.xml") +
            text(base + "src/main/res/values/strings_device_selfcheck.xml") +
            text(base + "src/main/res/values-zh-rCN/strings_device_selfcheck.xml")
        // 注释里保留的「原名叫什么」不算残留，只查字符串值。
        val values = XML_COMMENT.replace(strings, "")
        assertFalse("旧标题「稳定性与省电」还在字符串里", values.contains(">稳定性与省电<"))
        assertFalse("旧标题「设备与权限自检」还在字符串里", values.contains(">设备与权限自检<"))
        assertTrue("新标题必须到位", values.contains(">设备与稳定性自检<"))
    }

    private companion object {
        val XML_COMMENT = Regex("""<!--[\s\S]*?-->""")
    }
}
