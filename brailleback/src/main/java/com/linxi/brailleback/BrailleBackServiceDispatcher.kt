/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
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

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityWindowInfo
import com.googlecode.eyesfree.braille.display.BrailleInputEvent
import com.googlecode.eyesfree.utils.SettingsStore
import com.linxi.brailleback.ime.BrailleInputPolicy

/** 按 K2+第 39 格报时：盲文时间在屏上停 3 秒，然后自动恢复原来那一屏。 */
private const val TIME_FLASH_MILLIS = 3000L

/**
 * 点显器命令与导航溢出分发：从 [BrailleBackService] 拆出的命令路由层。
 *
 * 负责全局动作拦截、导航模式转交、搜索模式入口、输入法事件与盲文表级切换；
 * 不持有初始化链路与前后台保活逻辑。写成同包 internal 扩展函数，方法体与
 * 拆分前逐字一致；被扩展方需要访问的依赖引用在 [BrailleBackService] 里由
 * private 放宽为 internal。
 */

internal fun BrailleBackService.dispatchMappedInputEvent(event: BrailleInputEvent,
        content: Content) {
    // 未初始化时直接忽略；后面全部用这份局部快照。
    val switcher = modeSwitcher ?: return
    // Global commands can't be overriden.
    if (handleGlobalCommands(event)) {
        return
    }
    if (event.command == BrailleInputEvent.CMD_SHOW_POPUP_MESSAGE_HISTORY) {
        // 这条命令在服务端与 JNI 里早就存在（BrlttyWrapper 的 CUSTOM_KEY + 61），
        // 但一直没有消费者：键从硬件一路走到这里后被当未知命令吞掉。
        // 现在把最近的提示读出来——耳标响过就没了，这是唯一的回看入口。
        val text = feedbackManager?.formatMessageHistory()
        if (feedbackManager?.announce(text) != true) {
            // 没有读屏在跑时公告投不出去，至少给一个失败耳标，不要静默。
            feedbackManager?.emitFeedback(FeedbackManager.TYPE_COMMAND_FAILED)
        }
        return
    }
    if (event.command == BrailleInputEvent.CMD_TOGGLE_CURSOR_DOTS) {
        // K1+第1主定位键：直接翻转全局「显示光标点」，在其他软件里按也能开关。
        toggleCursorDotsSetting()
        return
    }
    if (BuildConfig.DEBUG
            && event.command == BrailleInputEvent.CMD_BRAILLE_KEY
            && event.argument == BrailleBackService.SWITCH_NAVIGATION_MODE_DOTS) {
        switcher.switchMode()
        return
    }
    if (event.command == BrailleInputEvent.CMD_TOGGLE_BRAILLE_MENU) {
        if (!BrailleBackService.LABELING_ENABLED) {
            return
        }
        // 菜单模式可能还没建起来（LABELING 关闭时），活跃与否都用同一份引用。
        val menuMode = brailleMenuNavigationMode
        if (menuMode?.isActive() == true) {
            switcher.overrideMode(null)
        } else {
            switcher.overrideMode(menuMode)
        }
        return
    }
    if (switcher.onMappedInputEvent(event, content)) {
        return
    }
    // Check native case after navigation mode handler to allow navigation
    // mode chance to deal with webview incremental search.
    if (event.command ==
            BrailleInputEvent.CMD_TOGGLE_INCREMENTAL_SEARCH) {
        // Search Navigation mode will handle disabling the mode.
        startSearchWithTutorial()
        return
    }
    if (imeHelper?.onInputEvent(event) == true) {
        return
    }
    if (event.command == BrailleInputEvent.CMD_BRAILLE_KEY
            && event.argument == BrailleInputPolicy.DOT8) {
        // 没有任何输入框接管时的点 8：旧实现一路落到末尾的「未知命令」。
        // 点 8 在六点表里是「上屏并回车」，没有缓冲可上屏、也没有输入框时，
        // 它唯一说得通的含义就是「激活当前焦点项」——与点显器回车键的预期、
        // 与触屏双击的含义都一致。有输入框时 IMENavigationMode 已经先接走，
        // 上屏语义不受影响；这里只兜住「谁都没接」的情况。
        switcher.onMappedInputEvent(
                BrailleInputEvent(BrailleInputEvent.CMD_ACTIVATE_CURRENT, 0, event.eventTime),
                content)
        // 失败提示已由导航模式发出，不再降级成「未知命令」二次播报。
        return
    }
    if (handleDisplayEditCommand(event)) {
        // 选择 / 剪贴板 / 按字符字词移动光标 / 切换键盘：以前一路落到末尾的
        // 「未知命令」。成败提示都在里面发过了。
        return
    }
    if (event.command == BrailleInputEvent.CMD_TOGGLE_BRAILLE_GRADE) {
        // 统一盲文表后，级切换直接在所选语言的六点与八点表之间切换。
        val translator = translatorManager ?: return
        val eightDot = translator.toggleBrailleDots()
        feedbackManager?.emitFeedback(
            if (eightDot) FeedbackManager.TYPE_GRADE_8_DOT
            else FeedbackManager.TYPE_GRADE_6_DOT)

        // If showing preference screen... update displayed preference.
        val refreshPrefIntent =
            Intent(SettingsActivity.INTENT_REFRESH_DISPLAY)
        refreshPrefIntent.setPackage(packageName)
        sendBroadcast(refreshPrefIntent)

        return
    }
    feedbackManager?.emitFeedback(FeedbackManager.TYPE_UNKNOWN_COMMAND)
}

internal fun BrailleBackService.handleGlobalCommands(event: BrailleInputEvent): Boolean {
    val success: Boolean
    when (event.command) {
        BrailleInputEvent.CMD_GLOBAL_HOME -> {
            success = performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        }
        BrailleInputEvent.CMD_GLOBAL_BACK -> {
            success = performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        }
        BrailleInputEvent.CMD_GLOBAL_RECENTS -> {
            success = performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
        }
        BrailleInputEvent.CMD_GLOBAL_NOTIFICATIONS -> {
            success = performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
        }
        BrailleInputEvent.CMD_HELP -> {
            success = runHelp()
        }
        BrailleInputEvent.CMD_SHOW_TIME -> {
            success = displayManager?.showMessage(
                BrailleTime.nowText(), TIME_FLASH_MILLIS) == true
        }
        BrailleInputEvent.CMD_SHOW_BATTERY -> {
            success = displayManager?.showMessage(
                BrailleBattery.nowText(this), TIME_FLASH_MILLIS) == true
        }
        BrailleInputEvent.CMD_OPEN_BRAILLE_APP -> {
            success = openBrailleAppIfNeeded()
        }
        else -> {
            return false
        }
    }
    if (!success) {
        feedbackManager?.emitFeedback(FeedbackManager.TYPE_COMMAND_FAILED)
    }
    // Don't fall through even if the command failed, we own these
    // commands.
    return true
}

/** K2+第 40 格：已经在本盲文软件里（书架/设置等任何页面）就静默忽略，否则把本软件调到前台。 */
@Suppress("TooGenericExceptionCaught", "SwallowedException")
// 无障碍窗口节点与启动 Activity 都跨系统边界，可能抛出多种运行时异常；失败按「无当前包 / 启动失败」处理。
internal fun BrailleBackService.openBrailleAppIfNeeded(): Boolean {
    val activePackage = try {
        windows.firstOrNull {
            it.isActive && it.type == AccessibilityWindowInfo.TYPE_APPLICATION
        }?.root?.packageName?.toString()
            ?: rootInActiveWindow?.packageName?.toString()
    } catch (e: RuntimeException) {
        null
    }
    if (activePackage == packageName) {
        return true
    }
    return try {
        val intent = packageManager.getLaunchIntentForPackage(packageName)?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
            or Intent.FLAG_ACTIVITY_CLEAR_TOP
            or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        startActivity(intent)
        true
    } catch (e: RuntimeException) {
        false
    }
}

/** 翻转全局「显示光标点」偏好，并让服务画面与设置页立刻跟着刷新。 */
private fun BrailleBackService.toggleCursorDotsSetting() {
    val prefs = SettingsStore.get(this)
    val key = getString(R.string.pref_cursor_dots_key)
    val enabled = !prefs.getBoolean(key, false)
    prefs.edit().putBoolean(key, enabled).apply()
    displayManager?.setCursorDotsEnabled(enabled)
    val refreshPrefIntent = Intent(SettingsActivity.INTENT_REFRESH_DISPLAY)
    refreshPrefIntent.setPackage(packageName)
    sendBroadcast(refreshPrefIntent)
}

internal fun BrailleBackService.dispatchPanLeftOverflow(content: Content) {
    // 未初始化时没有可用的导航模式，直接当作「到边界」处理。
    val switcher = modeSwitcher ?: return
    if (!switcher.onPanLeftOverflow(content)) {
        feedbackManager?.emitFeedback(FeedbackManager.TYPE_NAVIGATE_OUT_OF_BOUNDS)
    }
}

internal fun BrailleBackService.dispatchPanRightOverflow(content: Content) {
    // 同上：没有可用的导航模式就当作已到边界。
    val switcher = modeSwitcher ?: return
    if (!switcher.onPanRightOverflow(content)) {
        feedbackManager?.emitFeedback(FeedbackManager.TYPE_NAVIGATE_OUT_OF_BOUNDS)
    }
}

internal fun BrailleBackService.startSearchWithTutorial() {
    searchNavigationMode?.setInitialNodeToCurrent()
    // Try to start the search tutorial activity first. Only if it
    // doesn't start do we activate search mode.
    if (SearchTutorialActivity.tryStartActivity(this)) {
        return
    }
    startSearchMode()
}
