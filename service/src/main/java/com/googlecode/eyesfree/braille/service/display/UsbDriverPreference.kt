/*
 * Copyright (C) 2026 BrailleBack contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package com.googlecode.eyesfree.braille.service.display

/**
 * 记住「这块 USB 设备上次用哪个 brltty 驱动点亮」，下次连上直接用它。
 *
 * 为什么需要：CP210x（`10c4:ea60`）、FTDI 这类通用串口芯片被很多点显器共用，
 * brltty 的 native USB 表会把它们同时挂在多个驱动名下（实测 BrailleMemo 与
 * Seika 都命中）。连接流程按表顺序逐个试，第一候选常年失败：多等一次初始化
 * 超时、日志里多一条 `Couldn't initialize braille driver`，个别机型还会在半
 * 初始化阶段留下错误状态。
 *
 * 边界：只调顺序，不删候选。记住的驱动若在这台设备上失败，[prioritize] 排出
 * 的列表仍包含其余候选，[UsbDisplayConnection.tryNextDriver] 会照旧逐个回退，
 * 所以插上另一台同芯片但不同型号的设备也不会被锁死。
 *
 * 纯逻辑，零 Android 依赖，便于 JVM 单测。
 */
object UsbDriverPreference {

    /** 偏好文件名；键按 VID:PID 分开存，换设备互不影响。 */
    const val PREFS_NAME = "braille_usb_driver"

    private const val KEY_PREFIX = "driver_"

    /** `10c4:ea60` → `driver_10c4_ea60`。固定小写十六进制，避免大小写两套键。 */
    fun keyOf(vendorId: Int, productId: Int): String =
        KEY_PREFIX + "%04x_%04x".format(vendorId, productId)

    /**
     * 把 [remembered] 挪到候选列表首位，其余保持原序。
     *
     * 空值、不在候选里、本来就在首位、或候选不足两个时，原样返回同一对象，
     * 调用方可以据此判断有没有变化。
     */
    fun prioritize(candidates: List<String>, remembered: String?): List<String> {
        if (remembered.isNullOrEmpty() || candidates.size < 2) {
            return candidates
        }
        val index = candidates.indexOf(remembered)
        if (index <= 0) {
            return candidates
        }
        val out = ArrayList<String>(candidates.size)
        out.add(remembered)
        for (candidate in candidates) {
            if (candidate != remembered) {
                out.add(candidate)
            }
        }
        return out
    }
}
