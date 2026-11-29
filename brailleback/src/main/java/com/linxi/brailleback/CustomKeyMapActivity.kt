/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 盲文显示器按键自定义设置页（Compose）。
 *
 * 交互对照 Google TalkBack 的 `BrailleImeGestureCommandActivity` / `KeyBindingsCommandActivity`：
 * 按类别列出可编辑项、每项显示当前与默认动作、支持单条改回默认与一键全部复位。
 * 这里不采用「弹出层录制按键」的方式：盲人用户用手机读屏逐个选择动作更可靠，
 * 且能直接读出「当前 / 默认 / 实际按键名」三段信息；若点显器已连接，会从
 * `BrailleDisplayProperties.keyBindings` 补充该设备上真实的组合键名。
 *
 * 2026-11-23：界面从旧设置框架搬到 Compose（CustomKeyMapScreen）。
 * 类名、Manifest 声明、KeysGesturesComposeActivity 里的启动入口一字未改；
 * 落盘仍走 CustomKeyMapStore，Screen 不直接写偏好存储。
 */

package com.linxi.brailleback

import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.googlecode.eyesfree.braille.display.BrailleInputEvent
import com.googlecode.eyesfree.braille.display.Display
import com.googlecode.eyesfree.braille.display.DisplayClient
import com.linxi.brailleback.compose.CUSTOM_KEY_MAP_LEARN_VALUE
import com.linxi.brailleback.compose.CustomKeyMapLabels
import com.linxi.brailleback.compose.CustomKeyMapLearnLabels
import com.linxi.brailleback.compose.CustomKeyMapLearnState
import com.linxi.brailleback.compose.CustomKeyMapScreen
import com.linxi.brailleback.compose.KeyMapRow
import com.linxi.brailleback.keymap.BrailleKeyMapPolicy
import com.linxi.brailleback.keymap.CustomKeyMapStore
import com.linxi.brailleback.keymap.KeyProbeDescriber
import com.linxi.brailleback.keymap.KeyProbeSpeech
import com.linxi.brailleback.keymap.LearnedKey
import com.linxi.brailleback.utils.BrailleKeyBindingUtils

class CustomKeyMapActivity : AppCompatActivity(),
    Display.OnConnectionStateChangeListener, Display.OnInputEventListener {

    /** 当前自定义映射：源命令名 → 目标动作；无自定义时为空表。 */
    private var mappings by mutableStateOf<Map<String, String>>(emptyMap())

    /** 命令名 → 已连接设备上的真实组合键名；拿不到时为空，界面回退静态中文名。 */
    private var deviceKeyNames by mutableStateOf<Map<String, String>>(emptyMap())

    /** 「多个键指向同一动作」的分组数；0 表示不显示冲突提示。 */
    private var conflictCount by mutableStateOf(0)

    /** 正在为哪个功能指定按键（源命令名）；null 表示不在学习状态。 */
    private var learnTarget by mutableStateOf<String?>(null)

    /** 学习状态里已捕获的按键；null 表示还没按。 */
    private var learnedKey by mutableStateOf<LearnedKey?>(null)

    /** 学习状态里的提示语（键不能用、系统保留等）。 */
    private var learnNotice by mutableStateOf<String?>(null)

    /** 学习开始时刻：用来忽略打开面板瞬间由读屏焦点移动合成的导航事件。 */
    private var learnStartedAt = 0L

    private var displayClient: DisplayClient? = null

    private val mSpeech: KeyProbeSpeech by lazy { KeyProbeSpeech(this) }

    private lateinit var sourceValues: Array<String>
    private lateinit var actionValues: Array<String>
    private lateinit var actionLabels: Array<String>

    /** 命令 → 动作说明，来自帮助表，学习时用来翻译「这个键默认做什么」。 */
    private var mActionLabels: Map<Int, String> = emptyMap()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTitle(R.string.custom_key_map_title)

        sourceValues = resources.getStringArray(R.array.key_map_source_values)
        actionValues = resources.getStringArray(R.array.key_map_action_values)
        actionLabels = resources.getStringArray(R.array.key_map_action_labels)
        mActionLabels = buildActionLabels()

        mappings = CustomKeyMapStore.load(this)
        conflictCount = BrailleKeyMapPolicy.duplicateTargets(mappings).size

        // 标题栏交给 Compose 的 TopAppBar，避免两个标题栏叠加、读屏重复朗读。
        supportActionBar?.hide()

        setContent {
            val defaultAction = getString(R.string.custom_key_map_default_action)
            // 「按一下键来指定」排在最前：动作列表有二十多项，放在末尾要滚很久才碰得到。
            val optionValues = listOf(
                CUSTOM_KEY_MAP_LEARN_VALUE,
                BrailleKeyMapPolicy.DEFAULT_ACTION,
            ) + actionValues.toList()
            val optionLabels = listOf(
                getString(R.string.custom_key_map_learn_entry),
                defaultAction,
            ) + actionLabels.toList()

            val labels = CustomKeyMapLabels(
                title = getString(R.string.custom_key_map_title),
                instructionsTitle = getString(R.string.custom_key_map_instructions_title),
                instructions = getString(R.string.custom_key_map_instructions),
                sectionTitle = getString(R.string.custom_key_map_category_title),
                chooseHint = getString(R.string.compose_settings_choose),
                back = getString(R.string.compose_settings_back),
                resetTitle = getString(R.string.custom_key_map_reset_title),
                resetSummary = getString(R.string.custom_key_map_reset_summary),
                resetConfirmTitle = getString(R.string.custom_key_map_reset_confirm_title),
                resetConfirmMessage = getString(R.string.custom_key_map_reset_confirm_message),
                selected = getString(R.string.compose_settings_selected),
                unselected = getString(R.string.compose_settings_unselected),
                ok = getString(android.R.string.ok),
                cancel = getString(android.R.string.cancel),
            )

            val rows = sourceValues.map { source -> rowFor(source) }
            val conflictText = if (conflictCount > 0) {
                getString(R.string.custom_key_map_conflict, conflictCount)
            } else {
                null
            }

            CustomKeyMapScreen(
                labels = labels,
                rows = rows,
                optionLabels = optionLabels,
                optionValues = optionValues,
                currentValueOf = { source -> mappings[source] ?: BrailleKeyMapPolicy.DEFAULT_ACTION },
                conflictText = conflictText,
                onPickAction = ::pickAction,
                onResetAll = ::resetAll,
                onBack = { finish() },
                learnState = learnStateOrNull(),
                learnLabels = CustomKeyMapLearnLabels(
                    entry = getString(R.string.custom_key_map_learn_entry),
                    title = getString(R.string.custom_key_map_learn_title),
                    hint = getString(R.string.custom_key_map_learn_hint),
                    waiting = getString(R.string.custom_key_map_learn_waiting),
                    captured = getString(R.string.custom_key_map_learn_captured),
                    unsupported = getString(R.string.custom_key_map_learn_unsupported),
                    notRemappable = getString(R.string.custom_key_map_learn_not_remappable),
                    ok = getString(android.R.string.ok),
                    again = getString(R.string.custom_key_map_learn_again),
                    cancel = getString(android.R.string.cancel),
                ),
                onStartLearn = ::startLearn,
                onLearnConfirm = ::confirmLearn,
                onLearnAgain = ::retryLearn,
                onLearnCancel = ::cancelLearn,
            )
        }
    }

    /**
     * 学习面板要显示的只读快照；不在学习状态时返回 null，界面就不渲染面板。
     */
    private fun learnStateOrNull(): CustomKeyMapLearnState? {
        val target = learnTarget ?: return null
        val key = learnedKey
        return CustomKeyMapLearnState(
            title = getString(R.string.custom_key_map_learn_title, labelOf(target)),
            hint = getString(R.string.custom_key_map_learn_hint),
            capturedLine = if (key == null) {
                null
            } else {
                getString(
                    R.string.custom_key_map_learn_captured,
                    key.displayLabel,
                    key.defaultActionLabel ?: getString(R.string.custom_key_map_learn_no_default),
                )
            },
            notice = learnNotice,
            canConfirm = key != null && key.assignable,
        )
    }

    override fun onStart() {
        super.onStart()
        try {
            displayClient = DisplayClient(this).also {
                it.setOnConnectionStateChangeListener(this)
                it.setOnInputEventListener(this)
            }
            mSpeech.warmUp()
        } catch (e: Exception) {
            // 服务未启用或驱动不提供绑定时，界面仍完整可用，键名回落静态标签。
            Log.w(TAG, "无法连接点显器服务，按键名回退为静态标签", e)
            displayClient = null
        }
    }

    override fun onStop() {
        // 离开页面时无论停在哪一步都要恢复按键动作，否则整个读屏会卡在「按键没反应」。
        if (learnTarget != null) {
            learnTarget = null
            learnedKey = null
            learnNotice = null
            BrailleBackService.suppressInputForApp(false)
        }
        displayClient?.setOnInputEventListener(null)
        displayClient?.shutdown()
        displayClient = null
        super.onStop()
    }

    override fun onDestroy() {
        mSpeech.shutdown()
        super.onDestroy()
    }

    override fun onConnectionStateChanged(state: Int) {
        if (state != Display.STATE_CONNECTED) return
        runOnUiThread { loadDeviceKeyNames() }
    }

    // ------------------------------------------------------------------
    // 行数据装配（纯展示，落盘走 Store）
    // ------------------------------------------------------------------

    private fun rowFor(source: String): KeyMapRow {
        val target = BrailleKeyMapPolicy.resolvedTarget(mappings, source)
        val summary = getString(
            R.string.custom_key_map_current_summary,
            labelOf(target),
            labelOf(source),
        )
        val deviceKey = deviceKeyNames[source]
        val deviceKeyLine = if (!deviceKey.isNullOrBlank()) {
            getString(R.string.custom_key_map_device_key, deviceKey)
        } else {
            getString(R.string.custom_key_map_no_device)
        }
        return KeyMapRow(
            source = source,
            title = labelOf(source),
            summary = summary,
            deviceKeyLine = deviceKeyLine,
            dialogTitle = getString(R.string.custom_key_map_dialog_title, labelOf(source)),
        )
    }

    private fun labelOf(commandName: String): String {
        val index = actionValues.indexOf(commandName)
        return if (index >= 0 && index < actionLabels.size) {
            actionLabels[index]
        } else {
            commandName
        }
    }

    /** 与帮助页同一份动作说明；查不到的命令留空，交给调用方兜底。 */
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

    // ------------------------------------------------------------------
    // 动作改写 / 全量复位（单层映射，不递归；落盘统一走 CustomKeyMapStore）
    // ------------------------------------------------------------------

    private fun pickAction(source: String, target: String) {
        CustomKeyMapStore.setMapping(this, source, target)
        mappings = CustomKeyMapStore.load(this)
        conflictCount = BrailleKeyMapPolicy.duplicateTargets(mappings).size

        val actionLabel = if (target == BrailleKeyMapPolicy.DEFAULT_ACTION) {
            getString(R.string.custom_key_map_default_action)
        } else {
            labelOf(target)
        }
        Toast.makeText(
            this,
            getString(R.string.custom_key_map_saved, labelOf(source), actionLabel),
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun resetAll() {
        CustomKeyMapStore.resetAll(this)
        mappings = emptyMap()
        conflictCount = 0
        Toast.makeText(
            this, R.string.custom_key_map_reset_done, Toast.LENGTH_SHORT,
        ).show()
    }

    // ------------------------------------------------------------------
    // 按键学习：选中一个功能后，让用户直接按下想要的键（对照 TalkBack）
    // ------------------------------------------------------------------

    /**
     * 进入学习：服务侧先压住按键动作，用户按什么都不会真的执行。
     *
     * 没有连接点显器时直接拒绝：此时收不到物理按键，屏幕上任何导航事件都会被误认成
     * 「用户按下的键」（读屏焦点一动就来一条），学出来的是假键。
     */
    private fun startLearn(source: String) {
        val props = displayClient?.displayProperties
        if (props == null || props.keyBindings.isNullOrEmpty()) {
            val message = getString(R.string.custom_key_map_learn_need_display)
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            mSpeech.speak(message)
            return
        }
        learnTarget = source
        learnedKey = null
        learnNotice = null
        // 刚打开面板时读屏会移动一次焦点，这类合成事件不是用户想绑的键，先屏蔽一小段。
        learnStartedAt = SystemClock.uptimeMillis()
        BrailleBackService.suppressInputForApp(true)
        mSpeech.speak(getString(R.string.custom_key_map_learn_hint))
    }

    /** 重按：只清掉已捕获的键，不退出学习状态。 */
    private fun retryLearn() {
        learnedKey = null
        learnNotice = null
        mSpeech.speak(getString(R.string.custom_key_map_learn_waiting))
    }

    private fun cancelLearn() {
        val wasLearning = learnTarget != null
        learnTarget = null
        learnedKey = null
        learnNotice = null
        if (wasLearning) {
            BrailleBackService.suppressInputForApp(false)
        }
    }

    /**
     * 学习期间的所有按键都只用来「认键」。
     *
     * 触摸点、盲文点位、未登记按键不给绑定：它们没有稳定的命令码，
     * 写进映射表后下次很可能按不出来，或者语义已经被参数占掉。
     */
    override fun onInputEvent(event: BrailleInputEvent) {
        if (learnTarget == null) {
            return
        }
        if (SystemClock.uptimeMillis() - learnStartedAt < LEARN_SETTLE_MILLIS) {
            return
        }
        if (event.command == BrailleInputEvent.CMD_BRAILLE_KEY) {
            return
        }
        if (event.command == BrailleInputEvent.CMD_ROUTE ||
            event.command == BrailleInputEvent.CMD_LONG_PRESS_ROUTE ||
            event.command == BrailleInputEvent.CMD_RAW_DEVICE_COMMAND
        ) {
            learnedKey = null
            learnNotice = getString(R.string.custom_key_map_learn_unsupported)
            mSpeech.speak(learnNotice.orEmpty())
            return
        }

        val commandName = BrailleInputEvent.commandToString(event.command)
        val props = displayClient?.displayProperties
        val result = KeyProbeDescriber.describe(
            command = event.command,
            commandName = commandName,
            argument = event.argument,
            bindings = props?.keyBindings,
            friendlyKeyNames = props?.friendlyKeyNames ?: emptyMap(),
            actionLabels = mActionLabels,
            delimiter = getString(R.string.help_keyBindingDelimiter),
            routingLabel = getString(R.string.key_probe_routing_key),
        )
        val assignable = BrailleKeyMapPolicy.isRemappable(commandName)
        if (!result.matched || result.keyLabel.isBlank()) {
            // 设备键位表里没有这个命令 = 它不是这颗点显器上的实体键（多半是读屏焦点移动
            // 合成出来的导航命令）。绑上去等于绑了个下次按不出来的键。
            learnedKey = null
            learnNotice = getString(R.string.custom_key_map_learn_not_physical)
            mSpeech.speak(learnNotice.orEmpty())
            return
        }
        val actionLabel = result.actionLabel ?: labelOf(commandName).takeIf { it != commandName }
        val key = LearnedKey(
            commandName = commandName,
            keyLabel = result.keyLabel,
            defaultActionLabel = actionLabel,
            assignable = assignable,
        )
        learnedKey = key
        learnNotice = if (assignable) {
            null
        } else {
            getString(R.string.custom_key_map_learn_not_remappable)
        }
        mSpeech.speak(
            if (assignable) {
                getString(
                    R.string.custom_key_map_learn_captured,
                    key.displayLabel,
                    actionLabel ?: getString(R.string.custom_key_map_learn_no_default),
                )
            } else {
                getString(R.string.custom_key_map_learn_not_remappable_spoken, key.displayLabel)
            },
        )
    }

    /**
     * 确认保存：新键接管这个功能，原来的键解绑为「无动作」。
     *
     * 与 TalkBack 的 `KeyComboModel.saveKeyCombo / clearKeyCombo` 同向：
     * 一个动作只留一个键；用户后悔可以在这行改回默认，或整表复位。
     */
    private fun confirmLearn() {
        val source = learnTarget ?: return
        val key = learnedKey ?: return
        if (!key.assignable) {
            return
        }
        val target = BrailleKeyMapPolicy.learnTargetOf(mappings, source)

        CustomKeyMapStore.setMapping(this, key.commandName, target)
        if (key.commandName != source) {
            CustomKeyMapStore.setMapping(this, source, BrailleKeyMapPolicy.NO_ACTION)
        }
        mappings = CustomKeyMapStore.load(this)
        conflictCount = BrailleKeyMapPolicy.duplicateTargets(mappings).size
        cancelLearn()

        val message = getString(
            R.string.custom_key_map_learn_saved,
            key.displayLabel,
            labelOf(target),
            labelOf(source),
        )
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        mSpeech.speak(message)
    }

    // ------------------------------------------------------------------
    // 设备真实键名（渐进增强）：读取失败只记日志，保持静态标签。
    // ------------------------------------------------------------------

    private fun loadDeviceKeyNames() {
        try {
            val props = displayClient?.displayProperties ?: return
            val sorted = BrailleKeyBindingUtils.getSortedBindingsForDisplay(props)
            val friendlyNames = props.friendlyKeyNames
            val names = HashMap<String, String>()
            for (source in sourceValues) {
                val command = BrailleInputEvent.stringToCommand(source)
                if (command == BrailleInputEvent.CMD_NONE) continue
                val binding = BrailleKeyBindingUtils
                    .getBrailleKeyBindingForCommand(command, sorted) ?: continue
                val friendly = BrailleKeyBindingUtils.getFriendlyKeyNamesForCommand(
                    binding, friendlyNames, this,
                )
                if (!friendly.isNullOrBlank()) {
                    names[source] = friendly
                }
            }
            deviceKeyNames = names
        } catch (e: Exception) {
            Log.w(TAG, "读取点显器按键绑定失败，保持静态标签", e)
        }
    }

    private companion object {
        const val TAG = "CustomKeyMapActivity"

        /** 打开学习面板后这段时间内的输入一律忽略：读屏焦点移动会合成导航命令。 */
        const val LEARN_SETTLE_MILLIS = 600L
    }
}
