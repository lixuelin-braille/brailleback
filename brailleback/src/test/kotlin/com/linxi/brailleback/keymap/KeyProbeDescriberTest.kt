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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyProbeDescriberTest {

    private val friendly = mapOf(
        "K1" to "LeftButton",
        "K8" to "RightButton",
        "K3" to "LeftCtrlRight",
        "K7" to "RightCtrlRight",
    )

    private val actions = mapOf(
        BrailleInputEvent.CMD_NAV_PAN_LEFT to "向左平移",
        BrailleInputEvent.CMD_NAV_LINE_NEXT to "导航到下一行",
    )

    private fun binding(command: Int, vararg keys: String) =
        BrailleKeyBinding(command, arrayOf(*keys), false)

    /**
     * 单测里不调 `BrailleInputEvent.commandToString`：那个方法靠 `android.util.SparseArray`，
     * 纯 JVM 测试会因 "not mocked" 初始化失败。命令名由界面层传入，这里照同样方式喂进去。
     */
    private val commandNames = mapOf(
        BrailleInputEvent.CMD_NAV_PAN_LEFT to "CMD_NAV_PAN_LEFT",
        BrailleInputEvent.CMD_NAV_LINE_NEXT to "CMD_NAV_LINE_NEXT",
        BrailleInputEvent.CMD_ROUTE to "CMD_ROUTE",
        14 to "CMD_NAV_WINDOW_NEXT",
    )

    private fun describe(command: Int, argument: Int = 0, vararg bindings: BrailleKeyBinding) =
        KeyProbeDescriber.describe(
            command = command,
            commandName = commandNames[command] ?: "(unknown)",
            argument = argument,
            bindings = arrayOf(*bindings),
            friendlyKeyNames = friendly,
            actionLabels = actions,
            delimiter = " + ",
            routingLabel = "触摸点",
        )

    @Test
    fun singleKeyIsTranslatedToFriendlyNameAndAction() {
        val result = describe(
            BrailleInputEvent.CMD_NAV_PAN_LEFT, 0, binding(BrailleInputEvent.CMD_NAV_PAN_LEFT, "K1"))
        assertEquals("LeftButton", result.keyLabel)
        assertEquals("向左平移", result.actionLabel)
        assertTrue(result.matched)
    }

    @Test
    fun chordKeepsEveryKeyInOrder() {
        val result = describe(
            BrailleInputEvent.CMD_NAV_LINE_NEXT, 0,
            binding(BrailleInputEvent.CMD_NAV_LINE_NEXT, "K3", "K7"))
        assertEquals("LeftCtrlRight + RightCtrlRight", result.keyLabel)
        assertEquals("导航到下一行", result.actionLabel)
    }

    @Test
    fun shortestBindingWinsWhenTheSameCommandHasSeveral() {
        val result = describe(
            BrailleInputEvent.CMD_NAV_LINE_NEXT, 0,
            binding(BrailleInputEvent.CMD_NAV_LINE_NEXT, "K3", "K7"),
            binding(BrailleInputEvent.CMD_NAV_LINE_NEXT, "K3"))
        assertEquals("LeftCtrlRight", result.keyLabel)
    }

    @Test
    fun routingKeyReportsOneBasedCellPosition() {
        val result = describe(BrailleInputEvent.CMD_ROUTE, 4)
        assertEquals("触摸点 5", result.keyLabel)
        assertTrue(result.matched)
    }

    @Test
    fun unknownKeyFallsBackToCommandName() {
        val result = describe(14)
        assertFalse(result.matched)
        assertEquals("", result.keyLabel)
        assertEquals("CMD_NAV_WINDOW_NEXT", result.commandName)
    }

    @Test
    fun knownCommandWithoutHelpEntryHasNoActionLabel() {
        // 14 号命令在 CMD_NAMES 里有名字，但帮助表没收录（actions 里没有）。
        val result = describe(14, 0, binding(14, "K1"))
        assertTrue(result.matched)
        assertEquals("LeftButton", result.keyLabel)
        assertNull(result.actionLabel)
    }

    @Test
    fun bindingWithoutKeyNamesIsTreatedAsUnknown() {
        val result = describe(BrailleInputEvent.CMD_NAV_PAN_LEFT, 0,
            BrailleKeyBinding(BrailleInputEvent.CMD_NAV_PAN_LEFT, emptyArray(), false))
        assertFalse(result.matched)
        assertEquals("CMD_NAV_PAN_LEFT", result.commandName)
    }

    @Test
    fun nullBindingsDegradeToUnknownInsteadOfCrashing() {
        val result = KeyProbeDescriber.describe(
            command = BrailleInputEvent.CMD_NAV_PAN_LEFT,
            commandName = "CMD_NAV_PAN_LEFT",
            argument = 0,
            bindings = null,
            friendlyKeyNames = friendly,
            actionLabels = actions,
            delimiter = " + ",
            routingLabel = "触摸点",
        )
        assertFalse(result.matched)
        assertEquals("向左平移", result.actionLabel)
    }
}
