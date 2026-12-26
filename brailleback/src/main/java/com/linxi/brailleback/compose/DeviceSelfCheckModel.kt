/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 「设备与稳定性自检」的数据模型（纯 JVM，可单测）。
 *
 * 为什么单独一个文件：合并前的「设备与权限自检」与「稳定性与省电」两页各有自己的一份
 * 清单，合并后最容易出的事故就是「电池优化」「权限」两边都还留一份、以及两页的项各少一项。
 * 所以分组、项归属、去重、状态文案全部在这里定死，界面只负责取系统状态与渲染。
 *
 * 口径：
 * - 三个分组固定顺序「无障碍与连接 → 自启动与后台 → 省电」，顺序即读屏浏览顺序；
 * - 六个项一个不多一个不少（合并前两页的内容全部保留）；
 * - 「电池优化与权限」是电池白名单与权限（通知、蓝牙、USB）的唯一入口，全表只有这一行，
 *   其描述里写明「唯一入口」，避免用户在旧的两处各点一次；
 * - 状态只有三档：已开启 / 未开启 / 需手动，不用勾、不用图标（面向盲人用户）。
 */

package com.linxi.brailleback.compose

import com.linxi.brailleback.onboarding.SelfCheckStatus
import com.linxi.brailleback.onboarding.ServiceCause

/** 合并后的项标识；顺序无关，分组由 [DeviceSelfCheckModel.groups] 决定。 */
internal enum class DeviceCheckId {
    /** 无障碍服务是否启用。 */
    ACCESSIBILITY,

    /** USB / 点显连接（授权与插线状态）。 */
    USB_LINK,

    /** 自启动（厂商自启动开关）。 */
    AUTO_START,

    /** 厂商后台限制。 */
    VENDOR_BACKGROUND,

    /** 厂商独有步骤（加锁、OTG 等，只有文字路径，没有可跳转的系统页）。 */
    VENDOR_STEPS,

    /** 电池优化与权限：唯一入口，内含电池白名单 + 通知/蓝牙权限。 */
    BATTERY_PERMISSION,
}

/** 三档状态，必须能念成一个结论。 */
internal enum class DeviceCheckStatus {
    ON,
    OFF,
    /** 系统不给读数（没插设备、厂商权限被拒、或只有人工步骤）→ 念「需手动」。 */
    MANUAL,
}

/** 一个可聚焦行：[name] 项名，[status] 状态，[fix] 怎么修。 */
internal data class DeviceCheckRow(
    val id: DeviceCheckId,
    val name: String,
    val status: DeviceCheckStatus,
    val fix: String,
) {
    val statusText: String get() = DeviceSelfCheckModel.statusText(status)

    /** 读屏原文：项名 → 当前状态 → 怎么修。 */
    val readText: String get() = "$name，当前状态 $statusText，$fix"
}

/** 一个分组；空分组不渲染（界面层过滤，模型只保证结构）。 */
internal data class DeviceCheckGroup(val label: String, val rows: List<DeviceCheckRow>)

/**
 * 服务未就绪时按四因分类落到的修法分支；纯标签，文案由界面层取资源。
 * [DEFAULT] 从未启用 → 去无障碍设置启用；[RESTRICTED] 受限设置 → 先在应用详情放行；
 * [CLEANED] 被系统清理 → 走自启动/加锁；[UNKNOWN] 读不到原因 → 通用兜底检查。
 */
internal enum class ServiceFixTag { DEFAULT, RESTRICTED, CLEANED, UNKNOWN }

internal object DeviceSelfCheckModel {

    const val GROUP_LINK = "无障碍与连接"
    const val GROUP_BOOT = "自启动与后台"
    const val GROUP_POWER = "省电"

    fun statusText(status: DeviceCheckStatus): String = when (status) {
        DeviceCheckStatus.ON -> "已开启"
        DeviceCheckStatus.OFF -> "未开启"
        DeviceCheckStatus.MANUAL -> "需手动"
    }

    /** 正常状态最差的一档：任一项未开启就算未开启，读不到才算需手动。 */
    fun worst(vararg statuses: DeviceCheckStatus): DeviceCheckStatus {
        if (statuses.any { it == DeviceCheckStatus.OFF }) return DeviceCheckStatus.OFF
        if (statuses.any { it == DeviceCheckStatus.MANUAL }) return DeviceCheckStatus.MANUAL
        return DeviceCheckStatus.ON
    }

    /** 自检引擎结论 → 页面三档状态。 */
    fun mapEngineStatus(engine: SelfCheckStatus): DeviceCheckStatus = when (engine) {
        SelfCheckStatus.OK -> DeviceCheckStatus.ON
        SelfCheckStatus.NEED_ACTION -> DeviceCheckStatus.OFF
        SelfCheckStatus.UNKNOWN -> DeviceCheckStatus.MANUAL
    }

    /** 服务四因 → 页面修法分支。 */
    fun serviceFixTag(cause: ServiceCause): ServiceFixTag = when (cause) {
        ServiceCause.OK -> ServiceFixTag.DEFAULT
        ServiceCause.NEVER_ENABLED -> ServiceFixTag.DEFAULT
        ServiceCause.RESTRICTED_SETTINGS -> ServiceFixTag.RESTRICTED
        ServiceCause.CLEANED_BY_SYSTEM -> ServiceFixTag.CLEANED
        ServiceCause.AAPM_SUSPECTED, ServiceCause.UNKNOWN -> ServiceFixTag.UNKNOWN
    }

    /** 分组 → 项归属：写死在这里，界面不能自己另排一份。 */
    private val LAYOUT = listOf(
        GROUP_LINK to listOf(DeviceCheckId.ACCESSIBILITY, DeviceCheckId.USB_LINK),
        GROUP_BOOT to listOf(
            DeviceCheckId.AUTO_START,
            DeviceCheckId.VENDOR_BACKGROUND,
            DeviceCheckId.VENDOR_STEPS,
        ),
        GROUP_POWER to listOf(DeviceCheckId.BATTERY_PERMISSION),
    )

    /**
     * 按 [rows]（由界面采到的系统状态）装成三组。
     *
     * - 同一 [DeviceCheckId] 只允许出现一行：重复直接抛错，把「别留两份」变成编译期之外的硬约束；
     * - 缺项也不允许：六个id 必须齐（合并要求「两项内容一个都不能少」）。
     */
    fun groups(rows: List<DeviceCheckRow>): List<DeviceCheckGroup> {
        val byId = rows.associateBy { it.id }
        require(byId.size == rows.size) {
            "同一个项出现了两行：${rows.map { it.id }}"
        }
        val missing = LAYOUT.flatMap { it.second }.filterNot { byId.containsKey(it) }
        require(missing.isEmpty()) { "缺少自检项：$missing" }
        return LAYOUT.map { (label, ids) ->
            DeviceCheckGroup(label = label, rows = ids.map { id -> byId.getValue(id) })
        }.filter { it.rows.isNotEmpty() }
    }
}
