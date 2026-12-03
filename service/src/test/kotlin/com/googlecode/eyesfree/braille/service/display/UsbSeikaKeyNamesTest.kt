/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package com.googlecode.eyesfree.braille.service.display

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Seika（sk）走 USB 时，驱动上报的实体键叫 K1..K8。
 *
 * 这些名字必须登记在 friendlyKeyNames 里，否则
 * `BrlttyWrapper.getKeyMap()` 会把它们整条过滤掉，键位页只剩触摸点，
 * 界面就会误告「当前点显器没有实体按键」——实际用户按 K1/K8
 * 已经能产生 FWINLT/FWINRT。
 */
class UsbSeikaKeyNamesTest {

    @Test
    fun seikaUsbRegistersAllEightPhysicalKeys() {
        val keys = DeviceFinder.DeviceInfo.forUsb("sk", "10C4:EA60").getFriendlyKeyNames()
        for (index in 1..8) {
            assertTrue("K$index 必须登记友好名", keys.containsKey("K$index"))
        }
    }

    @Test
    fun otherUsbDriversKeepTheGenericTable() {
        // 通用表不能被 Seika 专属键名污染，否则别的设备会多出按不出来的键。
        val keys = DeviceFinder.DeviceInfo.forUsb("mm", "10C4:EA60").getFriendlyKeyNames()
        assertFalse(keys.containsKey("K1"))
    }
}
