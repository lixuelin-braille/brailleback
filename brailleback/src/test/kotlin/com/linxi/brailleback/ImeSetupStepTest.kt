package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 向导步骤推导的纯逻辑单测：不碰 Android，只验「两项系统状态 → 显示哪一步」。
 *
 * 原先这段逻辑藏在两个框架 Fragment 的 onCreateView 里，起不了 JVM 测试；
 * Compose 化时抽成 [IMESetupWizardActivity.stepFor]，这里锁住真值表。
 */
class ImeSetupStepTest {

    @Test
    fun imeDisabledShowsEnableStep() {
        assertEquals(
            "IME 没启用时必须先引导去启用，哪怕系统认为它是默认输入法",
            ImeSetupStep.NeedEnable,
            IMESetupWizardActivity.stepFor(imeEnabled = false, imeDefault = false),
        )
        assertEquals(
            ImeSetupStep.NeedEnable,
            IMESetupWizardActivity.stepFor(imeEnabled = false, imeDefault = true),
        )
    }

    @Test
    fun imeEnabledButNotDefaultShowsPickerStep() {
        assertEquals(
            ImeSetupStep.NeedDefault,
            IMESetupWizardActivity.stepFor(imeEnabled = true, imeDefault = false),
        )
    }

    @Test
    fun everythingReadyFinishesWizard() {
        assertNull(
            "两项都满足时向导应当直接关页",
            IMESetupWizardActivity.stepFor(imeEnabled = true, imeDefault = true),
        )
    }
}
