/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package com.linxi.brailleback

/**
 * 导航模式降级判据（纯 JVM 可测，不触碰 Android 框架类）。
 *
 * 标签提供方（`CustomLabelManager`）因签名不匹配等原因构造失败留空时，
 * 只跳过依赖标签的菜单模式；默认 / IME / 搜索导航模式不依赖标签管理器，
 * 照常装配，不被整条服务初始化中断。
 */
internal object NavigationModeGuard {

    /**
     * 能否装配菜单导航模式。
     *
     * @param labelManagerAvailable 标签管理器是否构造成功（非空）。
     */
    fun canCreateMenuMode(labelManagerAvailable: Boolean): Boolean =
        labelManagerAvailable
}
