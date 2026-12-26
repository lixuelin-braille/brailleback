/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

/**
 * 点显器报电量用的文案。
 *
 * 用系统电池 sticky 广播读取百分比和充电状态，不需要任何权限；
 * 极端情况下广播取不到时退回 BatteryManager 的容量属性（只有百分比）。
 */
internal object BrailleBattery {

    /** 纯格式化，便于单测：85% / 85% 充电中 / 100% 已充满。 */
    fun format(percent: Int, charging: Boolean = false, full: Boolean = false): String {
        val safe = percent.coerceIn(0, 100)
        return when {
            full -> "$safe% 已充满"
            charging -> "$safe% 充电中"
            else -> "$safe%"
        }
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    // 系统电池广播在个别 ROM 上注册失败会抛运行时异常，失败时继续走 BatteryManager 兜底。
    fun nowText(context: Context): String {
        val intent = try {
            context.registerReceiver(
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            )
        } catch (e: RuntimeException) {
            null
        }
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val percent = if (level >= 0 && scale > 0) {
            ((level * 100f) / scale).toInt().coerceIn(0, 100)
        } else {
            batteryManagerPercent(context)
        }
        if (percent < 0) return "电量读取失败"
        val status = intent?.getIntExtra(
            BatteryManager.EXTRA_STATUS,
            BatteryManager.BATTERY_STATUS_UNKNOWN
        ) ?: BatteryManager.BATTERY_STATUS_UNKNOWN
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || plugged != 0
        val full = status == BatteryManager.BATTERY_STATUS_FULL
        return format(percent, charging = charging, full = full)
    }

    private fun batteryManagerPercent(context: Context): Int {
        val manager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            ?: return -1
        return manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            .takeIf { it in 0..100 } ?: -1
    }
}
