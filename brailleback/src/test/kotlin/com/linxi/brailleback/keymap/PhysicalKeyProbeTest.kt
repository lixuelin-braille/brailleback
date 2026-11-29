/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package com.linxi.brailleback.keymap

import com.googlecode.eyesfree.braille.display.BrailleInputEvent
import com.googlecode.eyesfree.braille.display.BrailleKeyBinding
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 键位页要能区分「有实体键」和「只有触摸点」，否则纯显示器上会列出按不动
 * 的键，或者在空列表上让用户白找。
 */
class PhysicalKeyProbeTest {

    private fun binding(command: Int, vararg keys: String): BrailleKeyBinding =
        BrailleKeyBinding(command, keys.toList().toTypedArray(), false)

    @Test
    fun nullBindingsReportNoPhysicalKeys() {
        assertFalse(PhysicalKeyProbe.hasPhysicalKeys(null))
    }

    @Test
    fun emptyBindingsReportNoPhysicalKeys() {
        assertFalse(PhysicalKeyProbe.hasPhysicalKeys(emptyArray()))
    }

    @Test
    fun routingOnlyBindingsReportNoPhysicalKeys() {
        // Next Touch 40 这类纯显示器：驱动只报触摸点。
        val bindings = arrayOf(
            binding(BrailleInputEvent.CMD_ACTIVATE_CURRENT, "RoutingKey"),
            binding(BrailleInputEvent.CMD_ROUTE, "RoutingKey"),
        )
        assertFalse(PhysicalKeyProbe.hasPhysicalKeys(bindings))
    }

    @Test
    fun anyRealKeyReportsPhysicalKeys() {
        val bindings = arrayOf(
            binding(BrailleInputEvent.CMD_ACTIVATE_CURRENT, "RoutingKey"),
            binding(BrailleInputEvent.CMD_NAV_LINE_NEXT, "space"),
        )
        assertTrue(PhysicalKeyProbe.hasPhysicalKeys(bindings))
    }

    @Test
    fun keylessPlaceholderEntriesDoNotCount() {
        // 驱动里偶尔有点击命令但没给键名的占位条目，它按不出来。
        assertFalse(PhysicalKeyProbe.hasPhysicalKeys(arrayOf(
            binding(BrailleInputEvent.CMD_NAV_LINE_NEXT),
        )))
    }

    @Test
    fun longPressRoutingDoesNotCountAsPhysicalKey() {
        val bindings = arrayOf(
            binding(BrailleInputEvent.CMD_LONG_PRESS_ROUTE, "RoutingKey"),
            binding(BrailleInputEvent.CMD_LONG_PRESS_CURRENT, "RoutingKey"),
        )
        assertFalse(PhysicalKeyProbe.hasPhysicalKeys(bindings))
    }
}
