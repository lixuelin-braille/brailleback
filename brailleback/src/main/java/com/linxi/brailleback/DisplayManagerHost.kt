/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 应用内界面（阅读器、按键试听页）借用点显器的开关，从 DisplayManager 里分出来。
 * 这一组只关心「现在谁在独占、要不要吞按键」，不碰翻译、排版和刷新细节，
 * 所以放在同包的扩展文件里，和 Dispatch / Mapping / Overlays 一个路子。
 *
 * 两个开关的语义必须分清：
 * - 独占（hold）：压输出 + 吞按键，界面自己画点位；
 * - 只吞输入（suppress）：输出照旧，只是不让按键触发导航（帮助页要按键名字）。
 * hold / release 必须成对，[onForeignAppWindow] 是漏配对时的兜底。
 */

package com.linxi.brailleback

import com.googlecode.eyesfree.utils.LogUtils
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 应用内界面接管点显器：压输出、停输入，且不清屏。
 *
 * 不清屏是必需的——调用方刚把点位画上去，这条清屏命令会把它擦掉。
 */
internal fun DisplayManager.holdForHostApp() {
    if (!hostOwned) {
        hostOwned = true
        LogUtils.event("DisplayManager", "hold-host")
    }
    // 阅读器独占期间，服务的"空闲清屏"必须停：它只该清自己那份文字输出，
    // 不该在用户摸读时把整行擦掉。以前定时器照跑，安静满 3 分钟就清一次屏，
    // 阅读器要等下一次 500ms 刷新才画回来——摸到的就是"闪一下又回来"。
    idleClearTimer.cancel()
    displayHandler.post {
        runtimeState.update { it.copy(frozen = true) }
    }
}

/**
 * 应用内界面交还点显器：恢复输入，等前台界面稳定一拍再按焦点重画。
 *
 * 不立刻 refresh 的原因：交还发生在 onPause，此刻前台 Activity 正在重建，
 * 直接取「当前焦点」很容易拿到刚失效的节点，退出阅读器后第一屏会是空白
 * 或旧内容。留一拍让前台先落定。
 */
internal fun DisplayManager.releaseFromHostApp() {
    hostOwned = false
    LogUtils.event("DisplayManager", "release-host")
    displayScope.launch {
        runtimeState.update { it.copy(frozen = false) }
        delay(HOST_RELEASE_REFRESH_DELAY_MILLIS)
        refresh()
        // 交还后服务的空闲清屏重新计时，不能拿阅读器期间的空档去算。
        resetIdleTimer()
    }
}

/** 是否被应用内界面（阅读器等）独占：空闲清屏据此让路。 */
internal fun DisplayManager.isHostOwned(): Boolean = hostOwned

/**
 * 只吞输入、不动输出（按键试听页用）。
 *
 * 与 [holdForHostApp] 的区别：那个连输出一起冻住，界面自己画点位；
 * 这里输出照旧刷新，用户还能摸到屏幕，只是按键不再触发导航动作——
 * 帮助页要的是「这个键叫什么」，不是真去翻一页。
 */
internal fun DisplayManager.setInputSuppressedForApp(suppress: Boolean) {
    inputSuppressed = suppress
}

/**
 * 前台窗口换到了别的应用（TYPE_WINDOW_STATE_CHANGED 且包名不是本应用）。
 *
 * 兜底自愈：独占只在本应用前台时成立。万一因为异常路径漏了一次
 * release，hostOwned 会一直残留——压输出又吞按键，用户看到的就是
 * 「退出阅读器后无障碍彻底不动」。这里不依赖阅读器的 hold/release 配对。
 */
internal fun DisplayManager.onForeignAppWindow() {
    // 帮助页留下的「只吞输入」标记也要清：本应用已经不在前台，
    // 再吞下去用户会觉得点显器按键全失灵。
    inputSuppressed = false
    if (!hostOwned) {
        return
    }
    LogUtils.i(this, "前台已换到别的应用，交还点显器")
    releaseFromHostApp()
}
