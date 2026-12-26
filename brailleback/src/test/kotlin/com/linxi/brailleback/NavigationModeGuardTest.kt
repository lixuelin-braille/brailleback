package com.linxi.brailleback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯 JVM 覆盖菜单导航模式的降级判据（06-03）。
 *
 * 标签管理器不可用时只跳过菜单模式；判据本身不依赖 Android 框架类。
 */
class NavigationModeGuardTest {

    @Test
    fun menuModeSkippedWhenLabelManagerUnavailable() {
        assertFalse(NavigationModeGuard.canCreateMenuMode(false))
    }

    @Test
    fun menuModeAllowedWhenLabelManagerAvailable() {
        assertTrue(NavigationModeGuard.canCreateMenuMode(true))
    }
}
