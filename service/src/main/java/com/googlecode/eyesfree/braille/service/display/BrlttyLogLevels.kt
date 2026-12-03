/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.googlecode.eyesfree.braille.service.display

import android.util.Log

/**
 * `android.util.Log` 级别 → brltty 自身日志级别的映射。
 *
 * brltty 只有 0..7 八档（emergency…debug），和 Android 的 VERBOSE/DEBUG/INFO/
 * WARN/ERROR 不是一一对应：
 * - VERBOSE 与 DEBUG 都落到 brltty 的 `debug`（最细一档，驱动收发在这档）；
 * - ASSERT 及以上按 `error` 收口，避免没有对应档位时静默；
 * - 未知负数回落到默认 `info`。
 *
 * 名字必须能被 brltty 的 `isLogLevel` 按前缀匹配上（见
 * `Programs/parse.c:209`，它用输入长度去 strncasecmp 级别名），所以这里用
 * 完整单词，不用缩写。
 */
object BrlttyLogLevels {

    /**
     * 与 brltty 库里的 `systemLogLevel` 初始值保持一致（`Programs/log.c:54`）。
     *
     * 故意用 notice 而不是手册写的 information：正式包一直是这个量，映射成
     * information 会让 release 的日志凭空变多，256KB×4 的滚动文件转得更快。
     */
    const val DEFAULT = "notice"

    /**
     * 下一次建立驱动连接时要应用的 brltty 级别名。
     *
     * 放在这里而不是 [BrlttyWrapper] 的伴生对象里，是为了让设置页（
     * [com.linxi.brailleback.utils.PreferenceUtils]）在纯 JVM 单测里也能安全
     * 写入：碰 BrlttyWrapper 的伴生对象会触发 `System.loadLibrary`。
     */
    @Volatile
    private var pending: String = DEFAULT

    /** C 侧驱动线程独占，所以这里只记「待应用」，由下次 start 时推下去。 */
    fun pendingName(): String = pending

    fun setPending(androidLevel: Int) {
        pending = nameFor(androidLevel)
    }

    /** 直接按 brltty 规则记录（用于诊断包这种已知名字的场景）。 */
    fun setPendingName(name: String) {
        val trimmed = name.trim()
        if (trimmed.isNotEmpty()) {
            pending = trimmed
        }
    }

    fun nameFor(androidLevel: Int): String = when {
        // 小于 VERBOSE 的不是合法 Log 级别（含 -1、0），先挡掉，
        // 否则会被下面的 <= DEBUG 误判成 debug。
        androidLevel < Log.VERBOSE -> DEFAULT
        androidLevel <= Log.DEBUG -> "debug"
        androidLevel == Log.INFO -> DEFAULT
        androidLevel == Log.WARN -> "warning"
        androidLevel >= Log.ERROR -> "error"
        else -> DEFAULT
    }
}
