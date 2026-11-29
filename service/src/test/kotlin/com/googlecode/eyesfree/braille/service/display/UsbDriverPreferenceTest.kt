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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「记住上次成功的 USB 驱动」纯逻辑测试。
 *
 * 守住的语义：
 * 1) 键按 VID:PID 分开，十六进制统一小写，避免同一台设备两套键；
 * 2) 记住的驱动只被挪到首位，候选列表一个不少——插上同芯片的另一台设备
 *    如果这个驱动失败，tryNextDriver 仍能回退到其余候选；
 * 3) 没有记录、记录不在候选里、本来就在首位时，返回同一个列表实例，
 *    调用方可以据此判断顺序没变。
 */
class UsbDriverPreferenceTest {

    @Test
    fun 键按_VID_PID_分开且十六进制小写() {
        assertEquals("driver_10c4_ea60", UsbDriverPreference.keyOf(0x10c4, 0xea60))
        assertEquals("driver_0403_6001", UsbDriverPreference.keyOf(0x0403, 0x6001))
        // 同一数值的大小写写法不影响键：Int 本身没有大小写，这里守的是格式稳定。
        assertEquals(
            UsbDriverPreference.keyOf(0x10c4, 0xea60),
            UsbDriverPreference.keyOf(4292, 60000),
        )
    }

    @Test
    fun 记住的驱动被挪到首位其余保持原序() {
        val candidates = listOf("mm", "sk", "ht")
        val ordered = UsbDriverPreference.prioritize(candidates, "sk")
        assertEquals(listOf("sk", "mm", "ht"), ordered)
        assertEquals("候选不能少", 3, ordered.size)
        assertTrue("其余候选必须全部保留", ordered.containsAll(candidates))
    }

    @Test
    fun 记住的是最后一个也能置顶() {
        val candidates = listOf("mm", "sk", "ht")
        assertEquals(
            listOf("ht", "mm", "sk"),
            UsbDriverPreference.prioritize(candidates, "ht"),
        )
    }

    @Test
    fun 没有记录时原样返回同一实例() {
        val candidates = listOf("mm", "sk")
        assertSame(candidates, UsbDriverPreference.prioritize(candidates, null))
        assertSame(candidates, UsbDriverPreference.prioritize(candidates, ""))
    }

    @Test
    fun 记录不在候选里时原样返回_设备换型号也不锁死() {
        val candidates = listOf("mm", "sk")
        assertSame(candidates, UsbDriverPreference.prioritize(candidates, "al"))
    }

    @Test
    fun 已在首位时原样返回() {
        val candidates = listOf("sk", "mm")
        assertSame(candidates, UsbDriverPreference.prioritize(candidates, "sk"))
    }

    @Test
    fun 单个候选与空列表不崩() {
        val single = listOf("sk")
        assertSame(single, UsbDriverPreference.prioritize(single, "sk"))
        assertSame(single, UsbDriverPreference.prioritize(single, "mm"))
        val empty = emptyList<String>()
        assertSame(empty, UsbDriverPreference.prioritize(empty, "sk"))
    }
}
