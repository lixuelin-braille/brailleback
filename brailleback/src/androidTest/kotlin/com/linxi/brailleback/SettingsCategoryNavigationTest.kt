/*
 * 设置分类入口的点击闭环测试。
 *
 * 为什么单独一条：以前出过一次「设置里分类点击进不去、没反应」——settings.xml 里
 * 条目没落进文件，Preference 根本不存在，wireCategory 找一个 null 静默返回。
 * 那种 bug 编译能过、走查 JVM 单测和契约测试也过（key 字符串都在资源里），
 * 只有真的用手指点一下才会暴露。这条用例就是那个动作。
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
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import com.linxi.brailleback.compose.DeviceConnectionComposeActivity
import com.linxi.brailleback.compose.KeysGesturesComposeActivity
import com.linxi.brailleback.compose.StabilityComposeActivity
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsCategoryNavigationTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    /**
     * 当前 RESUMED 的 Activity 列表。必须在主线程读，测试线程读会拿到正在变的状态。
     *
     * 返回列表而不是单个：启动子屏的过渡瞬间，主屏可能还挂着 RESUMED，
     * 只取 firstOrNull 会读到「还没切走」的那个，表现为假失败。
     */
    private fun resumedActivities(): List<Activity> {
        var activities: List<Activity> = emptyList()
        instrumentation.runOnMainSync {
            activities = ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED)
                .toList()
        }
        return activities
    }

    private fun clickCategoryAndAssertOpens(
        titleRes: Int,
        expected: Class<out Activity>,
    ) {
        // 设置主屏已迁到 HomeContainerActivity 的设置 Tab。
        val intent = android.content.Intent(context, HomeContainerActivity::class.java)
            .putExtra(HomeContainerActivity.EXTRA_TAB, HomeContainerActivity.TAB_SETTINGS)
        ActivityScenario.launch<HomeContainerActivity>(intent).use { scenario ->
            assertTrue(
                "设置主屏没有到 RESUMED",
                scenario.state == Lifecycle.State.RESUMED,
            )

            val device = UiDevice.getInstance(instrumentation)
            val title = context.getString(titleRes)
            val row = findRow(device, title)
            requireNotNull(row) { "设置页上找不到分类「$title」（列表里向下滚了三次）" }.click()

            // 点击后是异步启动：等目标子屏进入 RESUMED，最多 8 秒。
            val deadline = System.currentTimeMillis() + 8000
            var current: List<Activity> = emptyList()
            while (System.currentTimeMillis() < deadline) {
                instrumentation.waitForIdleSync()
                current = resumedActivities()
                if (current.any { it.javaClass == expected }) break
                Thread.sleep(100)
            }

            assertTrue(
                "点「$title」后前台没有 ${expected.simpleName}，实际 RESUMED："
                    + current.joinToString { it.javaClass.simpleName },
                current.any { it.javaClass == expected },
            )
        }
    }

    /**
     * 分类不一定在首屏可见：屏幕小的设备上「稳定性与省电」要滚动才露出来，
     * uiautomator 的 By.text 只命中可见节点，所以找不到就在列表容器里往下滚。
     *
     * 不用「从屏幕坐标滑一把」：那在 Compose 列表上会被识别成点击，测试反而
     * 打开了别的分类（2026-12-05 实测过），滚动必须发给 scrollable 容器本身。
     */
    private fun findRow(device: UiDevice, title: String): UiObject2? {
        device.findObject(By.text(title))?.let { return it }
        val list = device.findObject(By.scrollable(true)) ?: return null
        repeat(3) {
            list.scroll(Direction.DOWN, 0.8f)
            device.waitForIdle()
            device.findObject(By.text(title))?.let { return it }
        }
        return null
    }


    @Test
    fun deviceCategoryOpensDeviceConnectionScreen() {
        clickCategoryAndAssertOpens(
            R.string.pref_category_device_title,
            DeviceConnectionComposeActivity::class.java,
        )
    }

    @Test
    fun keysCategoryOpensKeysGesturesScreen() {
        clickCategoryAndAssertOpens(
            R.string.pref_category_keys_title,
            KeysGesturesComposeActivity::class.java,
        )
    }

    @Test
    fun stabilityCategoryOpensStabilityScreen() {
        // 第六个入口是后加的，最容易在 settings.xml 里漏条目。
        clickCategoryAndAssertOpens(
            R.string.pref_category_stability_title,
            StabilityComposeActivity::class.java,
        )
    }
}
