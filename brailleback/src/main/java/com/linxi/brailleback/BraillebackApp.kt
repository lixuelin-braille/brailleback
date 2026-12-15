/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 应用入口。只做一件事：把深浅色钉死在浅色。
 *
 * 为什么不让它跟系统走：本应用的窗口主题、状态栏图标（windowLightStatusBar）
 * 与 Compose 配色是同一套「浅底深字」。系统切到深色后，三者就不再同向：
 * 窗口变深、正文仍是黑字（阅读页曾因此对比度掉到 1.04:1），状态栏图标也会
 * 白底白图标。这里统一钉住，剩下的由 values/themes.xml 与 compose/BrailleTheme.kt
 * 保证一致；真要做夜间模式，必须三处一起改，不能只改一处。
 */

package com.linxi.brailleback

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate

class BraillebackApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
    }
}
