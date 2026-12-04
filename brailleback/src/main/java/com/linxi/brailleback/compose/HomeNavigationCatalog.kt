/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 主屏底部导航的 Tab 数据表。
 *
 * 目前固定三个 Tab：
 * - [READING] 书籍阅读管理：内嵌原有书架（BookshelfScreen + BookshelfController）；
 * - [SETTINGS] 设置：复用原设置主屏的十一行三组（SettingsHomeCatalog / SettingsHomeScreen）；
 * - [TOOLBOX] 工具：图片转点显 / 数学公式转盲文 / 触觉图导出三个功能的统一入口
 *   （ToolboxScreen）。
 *
 * 顺序就是读屏的线性浏览顺序；新增 Tab 必须先在这里登记，单测按此表核对。
 *
 * 新增 Tab 只能追加在末尾：进程恢复时 [fromOrdinal] 按序号还原选中项，
 * 插在中间会让老用户恢复后落到错的 Tab（且是静默落错，盲人用户很难察觉）。
 */

package com.linxi.brailleback.compose

import androidx.annotation.StringRes
import com.linxi.brailleback.R

internal enum class HomeTab(@StringRes val titleRes: Int) {
    /** 第 1 个 Tab：书架与书籍阅读管理。 */
    READING(R.string.home_tab_reading_title),

    /** 第 2 个 Tab：设置。 */
    SETTINGS(R.string.home_tab_settings_title),

    /**
     * 第 3 个 Tab：工具。
     *
     * 必须追加在枚举末尾——[fromOrdinal] 按序号还原 Tab，插在中间会改变已有
     * Tab 的 ordinal，老用户进程恢复后就会落到错的 Tab。
     */
    TOOLBOX(R.string.home_tab_toolbox_title);

    companion object {
        /** 初始选中项：进入主屏默认落到设置档（用户 2026-11-26 要求）。 */
        val DEFAULT = SETTINGS

        /** 按序号还原 Tab；越界回落到默认 Tab（进程恢复等场景兜底）。 */
        fun fromOrdinal(ordinal: Int): HomeTab =
            entries.getOrNull(ordinal) ?: DEFAULT

        /**
         * 按偏好里存的小写值还原 Tab。
         *
         * 存字符串而不是 ordinal：以后即使调整枚举顺序，老用户的设置也不会
         * 静默落到另一个页面。未知值一律回落默认。
         */
        fun fromStorage(value: String?): HomeTab =
            entries.firstOrNull { it.storageValue == value } ?: DEFAULT
    }

    /** 偏好与日志里使用的稳定小写值；不随枚举名或顺序变化。 */
    val storageValue: String
        get() = when (this) {
            READING -> "reading"
            SETTINGS -> "settings"
            TOOLBOX -> "toolbox"
        }
}

/**
 * 「打开软件时进入哪个页面」的可选项。
 *
 * [LAST] 不直接对应某个 Tab，而是读 [HomeTab] 的最后一次选择；其余项是固定落点。
 * 顺序就是设置对话框里读屏的线性浏览顺序。
 */
internal enum class HomeStartTab(
    val storageValue: String,
    @StringRes val titleRes: Int,
) {
    LAST("last", R.string.pref_home_start_tab_last),
    READING("reading", R.string.pref_home_start_tab_reading),
    SETTINGS("settings", R.string.pref_home_start_tab_settings),
    TOOLBOX("toolbox", R.string.pref_home_start_tab_toolbox);

    /** 固定落点；[LAST] 返回 null，由调用方读取最后一次 Tab。 */
    val fixedTab: HomeTab?
        get() = when (this) {
            LAST -> null
            READING -> HomeTab.READING
            SETTINGS -> HomeTab.SETTINGS
            TOOLBOX -> HomeTab.TOOLBOX
        }

    companion object {
        /**
         * 默认仍是固定设置页，保持 1.1 之前「一打开就进设置」的行为不变；
         * 想跟随上次页面的人需要自己选 [LAST]。
         */
        val DEFAULT = SETTINGS

        fun fromStorage(value: String?): HomeStartTab =
            entries.firstOrNull { it.storageValue == value } ?: DEFAULT
    }
}
