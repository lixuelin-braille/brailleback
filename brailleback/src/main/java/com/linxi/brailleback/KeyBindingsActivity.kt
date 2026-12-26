/*
 * Copyright (C) 2012 Google Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.linxi.brailleback

import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.googlecode.eyesfree.braille.display.BrailleDisplayProperties
import com.googlecode.eyesfree.braille.display.BrailleInputEvent
import com.googlecode.eyesfree.braille.display.Display
import com.googlecode.eyesfree.braille.display.DisplayClient
import com.linxi.brailleback.compose.DisplayBinding
import com.linxi.brailleback.compose.KeyBindingsScreen
import com.linxi.brailleback.keymap.KeyProbeDescriber
import com.linxi.brailleback.keymap.KeyProbeResult
import com.linxi.brailleback.keymap.KeyProbeSpeech
import com.linxi.brailleback.keymap.PhysicalKeyProbe
import com.linxi.brailleback.utils.BrailleKeyBindingUtils

/**
 * Shows key bindings for the currently connected Braille display.
 *
 * 2026-11-18：界面从 `TextView + ListView` 换成 Compose（`key_bindings.xml` 已删除），
 * 取键位的逻辑一行没动 —— 它依赖 `BrailleDisplayProperties`，是这屏唯一的真逻辑。
 *
 * 2026-11-29：加了「按键试听」。用户按点显器上任意键，屏上显示、系统 TTS 念出
 * 「这是哪个键、做什么」，不用再在列表里翻行对照。
 */
class KeyBindingsActivity : ComponentActivity(),
        Display.OnConnectionStateChangeListener, Display.OnInputEventListener {

    private companion object {
        /** 同一格连点去重窗口。 */
        const val ROUTING_REPEAT_WINDOW_MILLIS = 800L

        /** 相邻两次触摸点播报的最小间隔，避免擦屏时连珠炮。 */
        const val ROUTING_MIN_INTERVAL_MILLIS = 250L

        // brltty 原始命令码（Headers/brl_cmds.h 的枚举值），只用于给
        // 「驱动有键、但我们没有语义命令」的按键起名字。
        const val BRL_CMD_ATTRUP = 0x07
        const val BRL_CMD_ATTRDN = 0x08
        const val BRL_CMD_HOME = 0x1D
        const val BRL_CMD_BACK = 0x1E
        const val BRL_CMD_RETURN = 0x1F
        const val BRL_CMD_CSRTRK = 0x28
        const val BRL_CMD_HELP = 0x31

        /** BRL_BLK_KEY_FUNCTION 的高字节。 */
        const val BRL_BLK_KEY_FUNCTION = 0x2000
    }
    private var mDisplay: DisplayClient? = null

    // 键位表由服务端回调填充，所以状态必须能触发重组。
    private var bindings by mutableStateOf<List<DisplayBinding>>(emptyList())

    // 只有触摸点、没有实体键的设备给一行提示；有实体键时保持 null。
    private var notice by mutableStateOf<String?>(null)

    // 最近一次按键的「这是什么键」结果；没按过时为 null。
    private var probe by mutableStateOf<KeyProbeResult?>(null)

    /** 命令 -> 动作说明，来自帮助表，按键时用来翻译动作名。 */
    private var mActionLabels: Map<Int, String> = emptyMap()

    private val mSpeech: KeyProbeSpeech by lazy { KeyProbeSpeech(this) }

    /** 上一次播报过的触摸点格子与时间，用于节流。 */
    private var lastRoutingPosition = -1
    private var lastRoutingAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mActionLabels = buildActionLabels()
        // 这屏用 BraillebackTheme（Theme.DeviceDefault），不是 AppCompat 主题，
        // 所以基类只能是 ComponentActivity；标题交给 Compose 的 TopAppBar。

        setContent {
            KeyBindingsScreen(
                title = getString(R.string.key_bindings_title),
                backLabel = getString(R.string.compose_settings_back),
                instructions = getString(R.string.key_bindings_instructions),
                bindings = bindings,
                notice = notice,
                probeHint = getString(R.string.key_probe_hint),
                probeKeyLabel = probe?.takeIf { it.matched }?.keyLabel,
                probeActionLabel = probe?.actionLabel,
                probeUnknown = probe?.takeIf { it.matched.not() }?.let {
                    getString(R.string.key_probe_unknown, it.commandName)
                },
                // 07-03：返回上一级（按键页），不再硬编码跳回设置主屏。
                onBack = { finish() },
            )
        }
    }

    override fun onStart() {
        super.onStart()
        val display = DisplayClient(this)
        mDisplay = display
        display.setOnConnectionStateChangeListener(this)
        display.setOnInputEventListener(this)
        mSpeech.warmUp()
        // 试听期间服务侧不执行按键动作，一个键只产生一句播报。
        BrailleBackService.suppressInputForApp(true)
        // 07-05：冷进入主动问一次当前连接态并刷新列表，不空等回调。
        display.poll()
        refreshBindings()
    }

    override fun onStop() {
        BrailleBackService.suppressInputForApp(false)
        mDisplay?.setOnInputEventListener(null)
        mDisplay?.shutdown()
        mDisplay = null
        super.onStop()
    }

    override fun onDestroy() {
        mSpeech.shutdown()
        super.onDestroy()
    }

    override fun onConnectionStateChanged(state: Int) {
        if (state == Display.STATE_CONNECTED) {
            refreshBindings()
        } else {
            // 07-05：断连清空旧列表，别把上一台设备的键位留在屏上。
            bindings = emptyList()
            notice = getString(R.string.key_bindings_not_connected)
        }
    }

    /**
     * 按键试听：把这次按键翻译成「键名 + 动作」，屏幕更新并念出来。
     *
     * 触摸点单独处理：手指擦过屏面会连续产生路由事件，所以同一格短时间内只报
     * 一次、两格之间也留最小间隔，既能让用户听到自己点的是第几格，又不会刷屏。
     * 盲文点位事件不参与（帮助页里没有输入框，读点没有意义）。
     */
    override fun onInputEvent(event: BrailleInputEvent) {
        if (event.command == BrailleInputEvent.CMD_BRAILLE_KEY) {
            // 点位键以前直接丢掉，按下去没有任何反馈；这里按点位念出来，
            // 用户才知道自己按的是第几点、有没有漏点。
            val label = getString(R.string.key_probe_braille_dots, dotNumbers(event.argument))
            probe = KeyProbeResult(label, null, BrailleInputEvent.commandToString(event.command), true)
            mSpeech.speak(label)
            return
        }
        if (event.command == BrailleInputEvent.CMD_ROUTE ||
            event.command == BrailleInputEvent.CMD_LONG_PRESS_ROUTE
        ) {
            if (!shouldReportRouting(event.argument)) {
                return
            }
        }
        if (event.command == BrailleInputEvent.CMD_RAW_DEVICE_COMMAND) {
            // 驱动里有键、但 BrailleBack 没有语义命令的键（例如侧边两条长键）。
            // 名字由原始 brltty 命令码翻译，动作一律「没有对应动作」。
            val label = rawKeyLabel(event.argument)
            probe = KeyProbeResult(label, null, BrailleInputEvent.commandToString(event.command), true)
            mSpeech.speak(getString(R.string.key_probe_spoken_no_action, label))
            return
        }
        val props = mDisplay?.displayProperties
        val result = KeyProbeDescriber.describe(
            command = event.command,
            commandName = BrailleInputEvent.commandToString(event.command),
            argument = event.argument,
            bindings = props?.keyBindings,
            friendlyKeyNames = props?.friendlyKeyNames ?: emptyMap(),
            actionLabels = mActionLabels,
            delimiter = getString(R.string.help_keyBindingDelimiter),
            routingLabel = getString(R.string.key_probe_routing_key),
        )
        probe = result
        if (!result.matched) {
            // 只在真的没找到键位时记一行，方便现场排查是哪个命令没登记。
            android.util.Log.w(
                "KeyProbe",
                "unmatched cmd=${event.command}(${result.commandName})" +
                    " bindings=${props?.keyBindings?.size ?: -1}"
            )
        }
        mSpeech.speak(spokenText(result))
    }

    /** 点位掩码 -> 「1、3、4」，掩码最低位是第 1 点。 */
    private fun dotNumbers(mask: Int): String {
        val dots = ArrayList<String>(8)
        for (dot in 1..8) {
            if (mask and (1 shl (dot - 1)) != 0) dots.add(dot.toString())
        }
        return if (dots.isEmpty()) {
            getString(R.string.key_probe_braille_dots_none)
        } else {
            dots.joinToString(getString(R.string.key_probe_dot_delimiter))
        }
    }

    /** 同一格连点只报一次；不同格之间也留一点间隔，免得擦屏时连珠炮。 */
    private fun shouldReportRouting(argument: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        val sameCell = argument == lastRoutingPosition
        if (sameCell && now - lastRoutingAt < ROUTING_REPEAT_WINDOW_MILLIS) {
            return false
        }
        if (now - lastRoutingAt < ROUTING_MIN_INTERVAL_MILLIS) {
            return false
        }
        lastRoutingPosition = argument
        lastRoutingAt = now
        return true
    }

    /**
     * 原始 brltty 命令码 -> 用户能听懂的名字。
     *
     * 只覆盖实际会从侧边键跑出来、又没有语义命令的那几个；其余按「未登记」处理。
     */
    private fun rawKeyLabel(rawCommand: Int): String = when (rawCommand) {
        BRL_CMD_RETURN -> getString(R.string.key_probe_raw_return_to_cursor)
        BRL_CMD_CSRTRK -> getString(R.string.key_probe_raw_cursor_tracking)
        BRL_CMD_ATTRUP -> getString(R.string.key_probe_raw_attr_up)
        BRL_CMD_ATTRDN -> getString(R.string.key_probe_raw_attr_down)
        BRL_CMD_HELP -> getString(R.string.key_probe_raw_help)
        BRL_CMD_HOME -> getString(R.string.key_probe_raw_home)
        BRL_CMD_BACK -> getString(R.string.key_probe_raw_back)
        else -> if (rawCommand and 0xF000 == BRL_BLK_KEY_FUNCTION) {
            getString(R.string.key_probe_raw_function_key, rawCommand and 0x00FF)
        } else {
            getString(R.string.key_probe_raw_unknown, String.format("0x%02X", rawCommand))
        }
    }

    private fun spokenText(result: KeyProbeResult): String = when {
        !result.matched -> getString(R.string.key_probe_spoken_unknown, result.commandName)
        result.actionLabel == null -> getString(R.string.key_probe_spoken_no_action, result.keyLabel)
        else -> getString(R.string.key_probe_spoken, result.keyLabel, result.actionLabel)
    }

    /** 帮助表里的命令 -> 动作说明，按键时用它把命令编号换成中文。 */
    private fun buildActionLabels(): Map<Int, String> {
        val commands = resources.getStringArray(R.array.help_supportedCommands)
        val descriptions = resources.getStringArray(R.array.help_commandDescriptions)
        val labels = HashMap<Int, String>()
        for (i in commands.indices) {
            val command = BrailleInputEvent.stringToCommand(commands[i])
            if (command == BrailleInputEvent.CMD_NONE) {
                continue
            }
            labels.putIfAbsent(command, descriptions[i])
        }
        return labels
    }

    /**
     * 重算键位列表与「无实体键」提示。
     *
     * 键位表由设备驱动决定：纯显示器（例如 Next Touch 40）只报触摸点，
     * 那时列表里只剩一两条路由键，必须明说设备没有实体键。
     */
    private fun refreshBindings() {
        val props = mDisplay?.displayProperties
        if (props == null) {
            // 07-05：还没连点显器，给一行明确提示，不空列表等用户找键。
            bindings = emptyList()
            notice = getString(R.string.key_bindings_not_connected)
            return
        }
        android.util.Log.i(
            "KeyProbe",
            "refreshBindings props=${props != null} bindings=${props.keyBindings.size}" +
                " cmds=" + props.keyBindings.joinToString(";") {
                    BrailleInputEvent.commandToString(it.command) + "=" + it.keyNames.joinToString("+")
                }
        )
        bindings = loadBindings()
        notice = if (PhysicalKeyProbe.hasPhysicalKeys(props.keyBindings)) {
            null
        } else {
            getString(R.string.key_bindings_no_physical_keys)
        }
    }

    private fun loadBindings(): List<DisplayBinding> {
        val props: BrailleDisplayProperties = mDisplay?.displayProperties ?: return emptyList()
        val sortedBindings = BrailleKeyBindingUtils.getSortedBindingsForDisplay(props)

        val result = ArrayList<DisplayBinding>()

        val supportedCommands = resources.getStringArray(R.array.help_supportedCommands)
        val descriptions = resources.getStringArray(R.array.help_commandDescriptions)
        val friendlyKeyNames = props.friendlyKeyNames
        for (i in supportedCommands.indices) {
            val name = supportedCommands[i]
            val command = BrailleInputEvent.stringToCommand(name)

            // 标签菜单命令只在 LABELING_ENABLED 时列出（版本门槛已随 minSdk 29 消失）。
            val labelingSupported = BrailleBackService.LABELING_ENABLED
            if (command == BrailleInputEvent.CMD_TOGGLE_BRAILLE_MENU && !labelingSupported) {
                continue
            }

            val binding = BrailleKeyBindingUtils.getBrailleKeyBindingForCommand(
                    command, sortedBindings) ?: continue

            val keys = BrailleKeyBindingUtils.getFriendlyKeyNamesForCommand(
                    binding, friendlyKeyNames, this)
            result.add(DisplayBinding(descriptions[i], keys))
        }
        return result
    }
}
