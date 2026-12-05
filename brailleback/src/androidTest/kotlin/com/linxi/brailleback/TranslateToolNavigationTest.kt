/*
 * 工具 Tab「盲汉翻译」入口的点击闭环测试。
 *
 * 为什么单独一条：工具箱是枚举 → when 分支 → Activity 的纯文本映射，编译期
 * 没有任何约束（映射写错、Forgot to register in manifest 都能编译通过），
 * 用户点下去却是「没反应」或者闪退。JVM 侧 [ToolboxCatalogTest] 只用文本断言
 * 钉住了映射字面量，钉不住「Activity 真的能拉起、页面真的能渲染」。
 *
 * 本条只验第一段：主屏 → 工具 Tab → 第二行 → 页面 RESUMED → 两个方向按钮在。
 * 翻译本身依赖 service 进程，由人工在模拟器上验过，不放进仪器测试（会随
 * 翻译表冷启动时间抖动）。
 */

package com.linxi.brailleback

import android.app.Activity
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import com.linxi.brailleback.translate.TranslateActivity
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TranslateToolNavigationTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    /** 当前 RESUMED 的 Activity 列表；过渡期主屏可能仍挂着 RESUMED，所以不用单个。 */
    private fun resumedActivities(): List<Activity> {
        var activities: List<Activity> = emptyList()
        instrumentation.runOnMainSync {
            activities = ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED)
                .toList()
        }
        return activities
    }

    @Test
    fun toolboxSecondRowOpensTranslateScreen() {
        ActivityScenario.launch<HomeContainerActivity>(
            android.content.Intent(context, HomeContainerActivity::class.java),
        ).use { scenario ->
            assertTrue(
                "主屏没有到 RESUMED",
                scenario.state == Lifecycle.State.RESUMED,
            )
            val device = UiDevice.getInstance(instrumentation)

            // 主屏默认落设置 Tab，先点底部「工具」。
            val toolboxTab = device.findObject(By.text(context.getString(R.string.home_tab_toolbox_title)))
            requireNotNull(toolboxTab) { "底部找不到「工具」Tab" }.click()
            device.waitForIdle()

            // 第二行是盲汉翻译；标题文案取自资源，跟随系统语言。
            val row = device.findObject(By.text(context.getString(R.string.translate_title)))
            requireNotNull(row) { "工具列表里找不到「盲汉翻译」" }.click()

            val deadline = System.currentTimeMillis() + 8000
            var current: List<Activity> = emptyList()
            while (System.currentTimeMillis() < deadline) {
                instrumentation.waitForIdleSync()
                current = resumedActivities()
                if (current.any { it.javaClass == TranslateActivity::class.java }) break
                Thread.sleep(100)
            }

            assertTrue(
                "点「盲汉翻译」后前台没有 TranslateActivity，实际 RESUMED："
                    + current.joinToString { it.javaClass.simpleName },
                current.any { it.javaClass == TranslateActivity::class.java },
            )

            // 两个方向按钮必须在，否则页面是「空壳」也照样能 RESUMED。
            assertTrue(
                "翻译页缺少「译成盲文」按钮",
                device.findObject(By.text(context.getString(R.string.translate_to_braille))) != null,
            )
            assertTrue(
                "翻译页缺少「译成汉字」按钮",
                device.findObject(By.text(context.getString(R.string.translate_to_hanzi))) != null,
            )
        }
    }
}
