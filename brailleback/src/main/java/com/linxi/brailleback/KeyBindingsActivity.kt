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

import android.content.Intent
import android.os.Bundle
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
                // 与原实现一致：返回箭头回设置主屏（CLEAR_TOP，不叠栈）。
                onBack = {
                    startActivity(
                        Intent(this@KeyBindingsActivity, SettingsActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    )
                },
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
    }

    override fun onStop() {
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
        }
    }

    /**
     * 按键试听：把这次按键翻译成「键名 + 动作」，屏幕更新并念出来。
     *
     * 触摸点和盲文点位不参与：手指在屏上滑一下会连续产生几十个路由事件，
     * 逐格念出来只会盖过用户真正关心的按键。
     */
    override fun onInputEvent(event: BrailleInputEvent) {
        when (event.command) {
            BrailleInputEvent.CMD_ROUTE,
            BrailleInputEvent.CMD_LONG_PRESS_ROUTE,
            BrailleInputEvent.CMD_BRAILLE_KEY -> return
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
        mSpeech.speak(spokenText(result))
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
        bindings = loadBindings()
        notice = if (PhysicalKeyProbe.hasPhysicalKeys(props?.keyBindings)) {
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
