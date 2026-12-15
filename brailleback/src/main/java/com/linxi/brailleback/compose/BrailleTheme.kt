/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 全应用唯一的 Compose 配色入口。
 *
 * 为什么固定浅色，不跟系统深浅色：
 * 应用窗口主题（values/themes.xml）是浅色的，状态栏图标按「浅底深图标」设置；
 * 一旦某一页的 Compose 配色跟着系统跑到深色，就会出现两个实际问题——
 * 正文变成「深底黑字」（对比度约 1.04:1，等于不可见），状态栏图标变成深色
 * 叠在深色栏上同样看不见。本应用的用户是盲人与低视力者，视觉通道只能有一条
 * 稳定的高对比方案，不能一半深一半浅。
 *
 * 所以：窗口主题、状态栏图标、Compose 配色三处必须同向。只在 [BrailleTheme]
 * 一处改配色，别在页面里各写一份 lightColorScheme()。
 */

package com.linxi.brailleback.compose

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

/** 全应用固定配色：浅底深字。需要换品牌色只改这里。 */
val BrailleLightColors = lightColorScheme()

/** 页面级主题包装：任何 setContent 的页面都必须套一层，避免拿到 Compose 默认值。 */
@Composable
fun BrailleTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = BrailleLightColors,
        typography = Typography(),
        content = content,
    )
}
