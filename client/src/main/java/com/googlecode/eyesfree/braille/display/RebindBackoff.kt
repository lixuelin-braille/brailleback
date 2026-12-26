/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package com.googlecode.eyesfree.braille.display

/**
 * 服务绑定失败后的退避策略（纯 JVM 可测，不依赖 Android 框架类）。
 *
 * 前 [MAX_FAST_ATTEMPTS] 次沿用指数退避（500ms 起步逐次移位翻倍），与历史节奏一致；
 * 封顶后不再快速重试，退到分钟级固定低频间隔周期回连——服务进程被回收 / 重启后
 * 仍能在客户端生命周期内自动找回，而不是永久停在错误态。
 *
 * 与 docs/143 的「重连防自激」口径一致：这里只决定两次重绑之间的等待间隔，
 * 不在客户端侧做设备级去重；启动期同来源广播成串到达的压制仍由服务侧
 * AutoRetryGate（最小间隔 + 同设备去重窗口）承担。
 */
object RebindBackoff {

    /** 快速退避阶段的最大尝试次数（沿用历史 5 次封顶）。 */
    const val MAX_FAST_ATTEMPTS = 5

    /** 首次快速重绑起步延迟。 */
    const val BASE_DELAY_MILLIS = 500L

    /** 封顶后的低频回连间隔（分钟级）。 */
    const val LOW_FREQUENCY_INTERVAL_MILLIS = 60_000L

    /**
     * 第 [attempt] 次（从 0 起）重绑之前应等待的间隔。
     * 负数入参按首次处理。
     */
    fun delayFor(attempt: Int): Long {
        val index = if (attempt < 0) 0 else attempt
        return if (index < MAX_FAST_ATTEMPTS) {
            BASE_DELAY_MILLIS shl index
        } else {
            LOW_FREQUENCY_INTERVAL_MILLIS
        }
    }

    /** 第 [attempt] 次是否已经进入低频档。 */
    fun isLowFrequency(attempt: Int): Boolean = attempt >= MAX_FAST_ATTEMPTS
}
