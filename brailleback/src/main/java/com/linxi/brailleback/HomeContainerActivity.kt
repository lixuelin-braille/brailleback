/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 应用主屏容器：底部导航承载「书籍阅读管理」「设置」「工具」三个 Tab。
 *
 * 设置 Tab 复用原设置主屏的全部接线（点显器状态监听、蓝牙/通知权限申请时机、
 * 分类入口接线表、偏好键归一），行为与原 SettingsActivity 一致；阅读 Tab 内嵌
 * 原书架；工具 Tab 是图片转点显 / 数学公式转盲文 / 触觉图导出三个功能的统一入口。
 * 子屏仍是各自独立 Activity，主屏没有 back stack。
 */

package com.linxi.brailleback

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.googlecode.eyesfree.utils.SettingsStore
import com.googlecode.eyesfree.braille.display.Display
import com.googlecode.eyesfree.braille.display.DisplayClient
import com.googlecode.eyesfree.braille.service.display.ConnectionProtocolPolicy
import com.googlecode.eyesfree.braille.service.display.UsbDisplayConnection
import com.linxi.brailleback.compose.BookshelfController
import com.linxi.brailleback.compose.BrailleDisplayComposeActivity
import com.linxi.brailleback.compose.DeviceConnectionComposeActivity
import com.linxi.brailleback.compose.DeviceSelfCheckComposeActivity
import com.linxi.brailleback.compose.DeveloperOptionsComposeActivity
import com.linxi.brailleback.compose.HomeAction
import com.linxi.brailleback.compose.HomeContainerScreen
import com.linxi.brailleback.compose.ShelfFilterUi
import com.linxi.brailleback.compose.HomeEntry
import com.linxi.brailleback.compose.HomeRowUi
import com.linxi.brailleback.compose.HomeSection
import com.linxi.brailleback.compose.HomeSectionUi
import com.linxi.brailleback.compose.HomeStartTab
import com.linxi.brailleback.compose.HomeTab
import com.linxi.brailleback.compose.KeysGesturesComposeActivity
import com.linxi.brailleback.compose.SettingsHomeCatalog
import com.linxi.brailleback.compose.SettingsChoiceDialog
import com.linxi.brailleback.compose.SoundBehaviorComposeActivity
import com.linxi.brailleback.compose.ToolboxTool
import com.linxi.brailleback.convert.ConvertActivity
import com.linxi.brailleback.export.ExportSettingsComposeActivity
import com.linxi.brailleback.split.BrfSplitActivity
import com.linxi.brailleback.dots.DotQueryActivity
import com.linxi.brailleback.help.MusicTranslateActivity
import com.linxi.brailleback.math.MathBrailleActivity
import com.linxi.brailleback.ocr.OcrCaptureActivity
import com.linxi.brailleback.tactile.TactileExportActivity
import com.linxi.brailleback.tactile.TactileStripActivity
import com.linxi.brailleback.translate.TranslateActivity
import com.linxi.brailleback.utils.LogFileWriter
import com.googlecode.eyesfree.utils.LogUtils

class HomeContainerActivity : AppCompatActivity(),
    Display.OnConnectionStateChangeListener,
    Display.OnConnectionChangeProgressListener {

    companion object {
        /** 从兼容别名 SettingsActivity 转回时指定落到设置 Tab。 */
        const val EXTRA_TAB = "com.linxi.brailleback.extra.HOME_TAB"
        const val TAB_SETTINGS = "settings"

        /** 「打开软件时进入」偏好的键；值与设置目录里的入口 key 同值。 */
        const val PREF_HOME_START_TAB = "home_start_tab"

        /** 最近一次用户选中的 Tab；给「记住上次」读。 */
        const val PREF_HOME_LAST_TAB = "home_last_tab"

        /** 首次启动自检入口提示是否已播报过；只播一句，不自动跳设置页。 */
        private const val PREF_SELFCHECK_HINT_SHOWN = "selfcheck_first_hint_shown"

        /** 本文件的日志标签。 */
        private const val TAG = "HomeContainerActivity"
    }

    /** 点显器客户端：Activity 级持有。主设置页只被动显示状态，不主动播报。 */
    private var mDisplay: DisplayClient? = null
    private var mConnectionState = Display.STATE_NOT_CONNECTED

    /** 无障碍服务是否已启用：主屏第一行的摘要跟着它变，回到前台要重算。 */
    private var mServiceEnabled by mutableStateOf(false)

    /** 书架控制器：阅读 Tab 内嵌原书架。 */
    private lateinit var bookshelfController: BookshelfController

    /** 当前 Tab；从二级页返回后回到离开时的 Tab。 */
    private var selectedTab by mutableStateOf(HomeTab.DEFAULT)

    /** 打开软件时默认落到哪；默认仍是设置，可在设置里改成「记住上次」。 */
    private var mStartTab by mutableStateOf(HomeStartTab.DEFAULT)

    /** 最近一次用户停留的 Tab；「记住上次」读它。 */
    private var mLastTab by mutableStateOf(HomeTab.DEFAULT)

    /** 启动页面选择对话框是否正在显示。 */
    private var showStartTabDialog by mutableStateOf(false)

    /**
     * 外部打开要求的落地 Tab。
     *
     * 只对「本次请求」有意义：值变化时 Compose 侧跟随一次，之后用户手动切 Tab
     * 不再被拽回去。
     */
    private var requestedTab by mutableStateOf<HomeTab?>(null)

    private val bluetoothPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()) {
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
            == PackageManager.PERMISSION_GRANTED) {
            mDisplay?.poll()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()) { }

    /** 分类入口的接线表：偏好键的实际取值 → 目标 Activity。 */
    private val categoryTargets: Map<String, Class<*>> by lazy {
        listOf(
            // 五个分类入口跳各自的 Compose 页。
            wireCategory(R.string.pref_category_device_key, DeviceConnectionComposeActivity::class.java),
            wireCategory(R.string.pref_category_keys_key, KeysGesturesComposeActivity::class.java),
            wireCategory(R.string.pref_category_braille_key, BrailleDisplayComposeActivity::class.java),
            wireCategory(R.string.pref_category_sound_behavior_key, SoundBehaviorComposeActivity::class.java),
            wireCategory(R.string.pref_category_developer_key, DeveloperOptionsComposeActivity::class.java),
            // 屏幕盲文键盘（移植自 TalkBack brailleime）不走这张表：入口在
            // onEntryClicked 里单独处理，见 openBrailleKeyboardSettings()。
        ).toMap()
    }

    private fun wireCategory(keyRes: Int, target: Class<*>): Pair<String, Class<*>> =
        getString(keyRes) to target

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 标题交给 Compose 的 TopAppBar，避免两个标题栏叠加、读屏重复朗读。
        supportActionBar?.hide()

        // 文件日志：无 adb 环境也能导出日志反馈问题。
        LogFileWriter.init(this)
        migrateConnectionProtocolPreference()

        val prefs = SettingsStore.get(this)
        mStartTab = HomeStartTab.fromStorage(prefs.getString(PREF_HOME_START_TAB, null))
        mLastTab = HomeTab.fromStorage(prefs.getString(PREF_HOME_LAST_TAB, null))

        val display = DisplayClient(this)
        mDisplay = display
        display.setOnConnectionStateChangeListener(this)
        display.setOnConnectionChangeProgressListener(this)

        mServiceEnabled = isServiceEnabled()

        bookshelfController = BookshelfController(this)
        bookshelfController.refreshList()
        // 书架多选时按返回先退出多选、清空勾选；其他情况照常交给系统。
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (selectedTab == HomeTab.READING && bookshelfController.selecting) {
                    val actions = bookshelfController.actions()
                    if (bookshelfController.dialog != null) {
                        actions.onDismissDialog()
                    } else {
                        actions.onBatchExit()
                    }
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })

        // 外部「用其他应用打开 / 分享到」：只在首次创建时解析一次。
        // 旋转重建沿用 savedInstanceState，不会把用户从阅读器再拽回来。
        val openWith = if (savedInstanceState == null) {
            OpenWithIntake.parse(this, intent)
        } else {
            null
        }
        if (savedInstanceState == null && openWith == null &&
            OpenWithIntake.isOpenWithIntent(intent)
        ) {
            // 对方应用只发了 intent 没带文件：说清下一步，别静默停在设置页。
            Toast.makeText(this, R.string.open_with_no_file, Toast.LENGTH_LONG).show()
        }

        requestedTab = if (openWith != null) HomeTab.READING else null
        selectedTab = when {
            openWith != null -> HomeTab.READING
            intent.getStringExtra(EXTRA_TAB) == TAB_SETTINGS -> HomeTab.SETTINGS
            else -> mStartTab.fixedTab ?: mLastTab
        }
        if (savedInstanceState == null) rememberLastTab(selectedTab)

        setContent {
            HomeContainerScreen(
                initialTab = selectedTab,
                requestedTab = requestedTab,
                readingLabels = bookshelfController.labels(),
                readingEntries = bookshelfController.entries,
                readingDialog = bookshelfController.dialog,
                readingActions = bookshelfController.actions(),
                readingSelecting = bookshelfController.selecting,
                readingSelected = bookshelfController.selected,
                readingFilter = ShelfFilterUi(
                    label = bookshelfController.filterLabel,
                    emptyText = bookshelfController.emptyText,
                    generation = bookshelfController.filterGeneration,
                ),
                settingsTitle = getString(R.string.brailleback_setup_title),
                settingsSections = homeSections(),
                settingsOpenHint = getString(R.string.compose_settings_open_hint),
                toolboxTitle = getString(R.string.toolbox_title),
                toolboxOpenHint = getString(R.string.toolbox_open_hint),
                tabLabels = HomeTab.entries.map { getString(it.titleRes) },
                selectedLabel = getString(R.string.compose_settings_selected),
                unselectedLabel = getString(R.string.compose_settings_unselected),
                onSettingsOpen = ::onEntryClicked,
                onToolPicked = ::openTool,
                onTabSelected = ::onTabSelected,
            )
            if (showStartTabDialog) {
                SettingsChoiceDialog(
                    title = getString(R.string.pref_home_start_tab_dialog_title),
                    entries = HomeStartTab.entries.map { getString(it.titleRes) },
                    values = HomeStartTab.entries.map { it.storageValue },
                    currentValue = mStartTab.storageValue,
                    cancelLabel = getString(R.string.compose_settings_cancel),
                    selectedLabel = getString(R.string.compose_settings_selected),
                    unselectedLabel = getString(R.string.compose_settings_unselected),
                    onSelect = ::setStartTab,
                    onDismiss = { showStartTabDialog = false },
                )
            }
        }
        if (openWith != null) {
            // 等主界面铺完再转交：从阅读器按返回时，下面是完整书架而不是一张空页。
            window.decorView.post {
                if (!isFinishing && !isDestroyed) OpenWithIntake.open(this, openWith)
            }
        } else {
            maybeAnnounceSelfCheckHint()
        }
    }

    /**
     * 已在前台时又收到一次外部打开（分屏、自家分享等）。
     *
     * 主入口是 singleTop，这时不会重建界面，只能就地转交；Tab 跟着落到阅读页。
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val openWith = OpenWithIntake.parse(this, intent) ?: return
        requestedTab = HomeTab.READING
        bookshelfController.refreshList()
        window.decorView.post {
            if (!isFinishing && !isDestroyed) OpenWithIntake.open(this, openWith)
        }
    }

    /**
     * 首次启动只播报一句自检入口提示。标记落默认偏好，与既有教程标记同一套存储；
     * 这里只 announce，绝不自动跳系统设置页——对盲人用户突然被跳页是灾难。
     */
    private fun maybeAnnounceSelfCheckHint() {
        val prefs = SettingsStore.get(this)
        if (prefs.getBoolean(PREF_SELFCHECK_HINT_SHOWN, false)) return
        prefs.edit().putBoolean(PREF_SELFCHECK_HINT_SHOWN, true).apply()
        window.decorView.post {
            window.decorView.announceForAccessibility(
                getString(R.string.selfcheck_first_launch_hint)
            )
        }
    }

    override fun onResume() {
        super.onResume()
        // 用户回到本界面说明本人在场，允许下一次连接再弹一次 USB 授权框。
        UsbDisplayConnection.allowPermissionPromptAgain()
        requestBluetoothPermissions()
        // 用户可能刚从系统无障碍设置里启用/停用服务，摘要必须跟着变。
        mServiceEnabled = isServiceEnabled()
        bookshelfController.refreshList()
        // 从阅读器回到书架（本界面的阅读 Tab）：把点显器清空。
        // 阅读器 onPause 交还了点显器，屏上还留着上一本书的点位，
        // 书架这边不该继续摸到那本书的正文。
        BrailleBackService.clearDisplayContent()
        Log.d("BrailleShelf", "home clear display")
    }

    override fun onDestroy() {
        mDisplay?.shutdown()
        mDisplay = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // 主屏数据与点击
    // ------------------------------------------------------------------

    private fun homeSections(): List<HomeSectionUi> = HomeSection.entries.map { section ->
        HomeSectionUi(
            title = getString(section.titleRes),
            rows = SettingsHomeCatalog.entriesOf(section).map { entry ->
                HomeRowUi(
                    key = entry.key,
                    title = getString(entry.titleRes),
                    summary = summaryOf(entry),
                )
            },
        )
    }

    private fun summaryOf(entry: HomeEntry): String = when (entry.key) {
        PREF_HOME_START_TAB -> startTabSummary()
        "setup_service" -> if (mServiceEnabled) {
            getString(R.string.pref_setup_service_enabled)
        } else {
            getString(entry.summaryRes)
        }
        else -> getString(entry.summaryRes)
    }

    /** 设置页那一行要能直接听出「现在会进哪」，不能只写一句静态说明。 */
    private fun startTabSummary(): String =
        if (mStartTab == HomeStartTab.LAST) {
            getString(
                R.string.pref_home_start_tab_summary_last,
                getString(mLastTab.titleRes),
            )
        } else {
            getString(
                R.string.pref_home_start_tab_summary,
                getString(mStartTab.titleRes),
            )
        }

    private fun onEntryClicked(key: String) {
        val entry = SettingsHomeCatalog.entryOf(key) ?: return
        when (val action = entry.action) {
            is HomeAction.Screen -> {
                categoryTargets[getString(action.keyRes)]
                    ?.let { startActivity(Intent(this, it)) }
            }
            // 书架入口：直接切到阅读 Tab，不再单独跳 BookshelfActivity。
            HomeAction.Bookshelf -> {
                requestedTab = HomeTab.READING
                rememberLastTab(HomeTab.READING)
            }
            // 启用服务引导：直接进系统无障碍设置，用户自己找到本应用。
            HomeAction.AccessibilitySettings ->
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            // 启动页面：弹单选框，选项就是三个 Tab + 记住上次。
            HomeAction.StartTab -> showStartTabDialog = true
            // 屏幕盲文键盘（移植自 TalkBack brailleime）。
            // 键盘设置页依赖 TalkBackForBrailleIme，后者在 BrailleBackService 连接时注入，
            // 因此服务未启用时先提示、不跳转，避免进入后空指针。
            HomeAction.BrailleKeyboard -> openBrailleKeyboardSettings()
            HomeAction.Licenses -> startActivity(
                WebViewDialog.getIntent(
                    this, R.string.pref_os_license_title, "file:///android_asset/licenses.html"
                )
            )
            HomeAction.ExportSettings ->
                startActivity(Intent(this, ExportSettingsComposeActivity::class.java))
            HomeAction.SelfCheck ->
                startActivity(Intent(this, DeviceSelfCheckComposeActivity::class.java))
        }
    }

    private fun announceTab(tab: HomeTab) {
        window.decorView.announceForAccessibility(
            getString(R.string.home_tab_switched_announce, getString(tab.titleRes)))
    }

    /** 用户手动切 Tab：先记住它，再播报，保证「记住上次」不是上次开机时的旧值。 */
    private fun onTabSelected(tab: HomeTab) {
        rememberLastTab(tab)
        announceTab(tab)
    }

    private fun rememberLastTab(tab: HomeTab) {
        mLastTab = tab
        SettingsStore.get(this).edit()
            .putString(PREF_HOME_LAST_TAB, tab.storageValue)
            .apply()
    }

    /** 选中「打开软件时进入」；写入后立刻更新设置行的摘要。 */
    private fun setStartTab(value: String) {
        val tab = HomeStartTab.fromStorage(value)
        mStartTab = tab
        SettingsStore.get(this).edit()
            .putString(PREF_HOME_START_TAB, tab.storageValue)
            .apply()
        showStartTabDialog = false
        window.decorView.post {
            window.decorView.announceForAccessibility(
                getString(R.string.pref_home_start_tab_changed, getString(tab.titleRes))
            )
        }
    }

    private fun openBrailleKeyboardSettings() {
        // 无障碍服务没开时，先装输入法自带的独立宿主，设置页才能拿到桥接（查询输入法启用状态等）。
        BrailleIME.ensureStandaloneHostIfNeeded(applicationContext)
        startActivity(
            Intent(
                this,
                com.google.android.accessibility.brailleime.settings
                    .BrailleImePreferencesActivity::class.java,
            )
        )
    }

    // ------------------------------------------------------------------
    // 工具箱入口
    // ------------------------------------------------------------------

    /**
     * 工具 Tab 里选中一个工具：直接进它自己的页面。
     *
     * 五个功能页都是既有页面，进页后会由各自标题栏播报一次标题，所以这里
     * 静默跳转、不再额外 Toast，避免「提示音 + 标题」叠着念两遍。
     *
     * 入口无条件列出，不做开关门控；实验性只体现在摘要文案「（实验功能）」上。
     */
    private fun openTool(tool: ToolboxTool) {
        val target = when (tool) {
            ToolboxTool.OCR -> OcrCaptureActivity::class.java
            ToolboxTool.TRANSLATE -> TranslateActivity::class.java
            ToolboxTool.CONVERT -> ConvertActivity::class.java
            ToolboxTool.BRF_SPLIT -> BrfSplitActivity::class.java
            ToolboxTool.DOTS -> DotQueryActivity::class.java
            ToolboxTool.STRIP -> TactileStripActivity::class.java
            ToolboxTool.MATH -> MathBrailleActivity::class.java
            ToolboxTool.MUSIC -> MusicTranslateActivity::class.java
            ToolboxTool.EXPORT -> TactileExportActivity::class.java
        }
        Log.d(TAG, "open tool: ${tool.name} -> ${target.simpleName}")
        startActivity(Intent(this, target))
    }

    // ------------------------------------------------------------------
    // 旧协议值归一（与 DeviceConnectionComposeActivity 同一策略）
    // ------------------------------------------------------------------

    /** 旧版六种协议值归一到「蓝牙 / USB」，避免两处读到不同值。 */
    private fun migrateConnectionProtocolPreference() {
        val prefs = SettingsStore.get(this)
        val key = getString(R.string.pref_connection_protocol_key)
        // 缺键是新用户：不落库、不归一化，读路径按 AUTO 默认；已有值才做旧口径迁移。
        val value = prefs.getString(key, null) ?: return
        val normalized = ConnectionProtocolPolicy.normalize(value)
        if (value != normalized) {
            prefs.edit().putString(key, normalized).apply()
        }
    }

    // ------------------------------------------------------------------
    // 点显器连接状态（只更新界面，不播报）
    // ------------------------------------------------------------------

    override fun onConnectionStateChanged(state: Int) {
        // 主设置页只念"连上了"这一句；失败、扫描失败、驱动表不匹配之类只更新状态行，
        // 不再一条条念（后台自动连接会反复跳状态，逐条念就是"一打开就一串提示"）。
        val wasConnected = mConnectionState == Display.STATE_CONNECTED
        mConnectionState = state
        if (!wasConnected && state == Display.STATE_CONNECTED) {
            window.decorView.announceForAccessibility(getText(R.string.connstate_connected))
        }
    }

    override fun onConnectionChangeProgress(description: String?) {
        // 进度只影响状态行文案，不朗读。主设置页没有「连接」按钮，
        // 打开就自动连接的后台进度一旦逐条播报，用户一进设置就被灌一串提示。
    }

    // ------------------------------------------------------------------
    // 启用服务状态
    // ------------------------------------------------------------------

    private fun isServiceEnabled(): Boolean {
        val expected = ComponentName(this, BrailleBackService::class.java)
        val manager = getSystemService(Context.ACCESSIBILITY_SERVICE)
            as? AccessibilityManager ?: return false
        return try {
            manager.getEnabledAccessibilityServiceList(
                AccessibilityServiceInfo.FEEDBACK_ALL_MASK
            ).any { info ->
                val serviceInfo = info.resolveInfo?.serviceInfo
                serviceInfo != null &&
                    ComponentName(serviceInfo.packageName, serviceInfo.name) == expected
            }
        } catch (e: SecurityException) {
            // 厂商限制查询时按「未启用」处理，但记一笔：否则用户只会看到摘要一直是
            // 「未启用」，日志里却什么都没有，排查时无从下手。
            LogUtils.logWithTag(android.util.Log.WARN, "HomeContainerActivity", "%s", e.toString())
            false
        }
    }

    // ------------------------------------------------------------------
    // 蓝牙权限（Android 12+）
    // ------------------------------------------------------------------

    private fun requestBluetoothPermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            val missing = ArrayList<String>(2)
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)
                != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.BLUETOOTH_SCAN)
            }
            if (missing.isNotEmpty()) {
                bluetoothPermissionLauncher.launch(missing.toTypedArray())
            }
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(
                Manifest.permission.POST_NOTIFICATIONS
            )
        }
    }
}
