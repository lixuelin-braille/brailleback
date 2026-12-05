/*
 * 工具 Tab「点位查字」入口的点击闭环测试。
 *
 * 为什么单独一条：工具箱是枚举 → when 分支 → Activity 的纯文本映射，编译期
 * 没有任何约束（映射写错、忘了注册 manifest 都能编译通过），用户点下去却是
 * 「没反应」或者闪退。JVM 侧 [ToolboxCatalogTest] 只用文本断言钉住了映射字面量，
 * 钉不住「Activity 真的能拉起、页面真的能渲染」。
 *
 * 本条只验第一段：主屏 → 工具 Tab → 第四行 → 页面 RESUMED → 查询按钮在。
 * 点位解析、读法、Unicode 换算由 JVM 单测覆盖；反译与正向要等 service 冷启动，
 * 不放进仪器测试。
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
import com.linxi.brailleback.dots.DotQueryActivity
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DotToolNavigationTest {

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
    fun toolboxFourthRowOpensDotLookupScreen() {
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

            // 第四行是点位查字；标题文案取自资源，跟随系统语言。
            val row = device.findObject(By.text(context.getString(R.string.dots_title)))
            requireNotNull(row) { "工具列表里找不到「点位查字」" }.click()

            val deadline = System.currentTimeMillis() + 8000
            var current: List<Activity> = emptyList()
            while (System.currentTimeMillis() < deadline) {
                instrumentation.waitForIdleSync()
                current = resumedActivities()
                if (current.any { it.javaClass == DotQueryActivity::class.java }) break
                Thread.sleep(100)
            }

            assertTrue(
                "点「点位查字」后前台没有 DotQueryActivity，实际 RESUMED："
                    + current.joinToString { it.javaClass.simpleName },
                current.any { it.javaClass == DotQueryActivity::class.java },
            )

            // 查询按钮必须在，否则页面是「空壳」也照样能 RESUMED。
            assertTrue(
                "点位查字页缺少「查询」按钮",
                device.findObject(By.text(context.getString(R.string.dots_query))) != null,
            )
        }
    }
}
