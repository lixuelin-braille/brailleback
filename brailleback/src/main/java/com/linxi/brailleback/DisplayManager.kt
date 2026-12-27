/*
 * Copyright (C) 2012 Google Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.linxi.brailleback

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Message
import android.os.PowerManager
import android.os.SystemClock
import com.googlecode.eyesfree.utils.SettingsStore
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.googlecode.eyesfree.braille.display.BrailleInputEvent
import com.googlecode.eyesfree.braille.display.Display
import com.googlecode.eyesfree.braille.display.DisplayClient
import com.googlecode.eyesfree.braille.translate.TranslationResult
import com.linxi.brailleback.keymap.CustomKeyMapStore
import com.linxi.brailleback.wrapping.HeadingLayout
import com.linxi.brailleback.wrapping.ParagraphIndent
import com.linxi.brailleback.wrapping.SimpleWrapStrategy
import com.linxi.brailleback.wrapping.WrapStrategy
import com.googlecode.eyesfree.utils.LogUtils
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Keeps track of the current display content and handles panning.
 */
@SuppressLint("InvalidWakeLockTag")
class DisplayManager(
    private val translatorManager: TranslatorManager,
    internal val context: BrailleBackService,
    panOverflowListenerArg: OnPanOverflowListener,
    connectionStateChangeListenerArg: Display.OnConnectionStateChangeListener,
    mappedInputEventListenerArg: OnMappedInputEventListener
) : Display.OnConnectionStateChangeListener,
        Display.OnInputEventListener,
        TranslatorManager.OnTablesChangedListener,
        SharedPreferences.OnSharedPreferenceChangeListener {

    // 光标点/焦点点叠加（第 7、8 点）的实际值见 DisplayRuntimeState.cursorDots：
    // 八点显示器上这些点会真的凸起来，所以默认关闭；光标位置仍参与自动平移。

    /**
     * Callback interface for notifying interested callers when the display is
     * panned out of the available content.  A typical reaction to such an
     * event would be to move focus to a different area of the screen and
     * display it.
     */
    interface OnPanOverflowListener {
        fun onPanLeftOverflow(content: Content)
        fun onPanRightOverflow(content: Content)
    }

    /**
     * Listener for input events that also get information about the current
     * display content and position mapping for commands with a positional
     * argument.
     */
    interface OnMappedInputEventListener {
        /**
         * Handles an input [event] that was received when
         * [content] was present on the display.
         *
         * If the input event has a positional argument, it is mapped
         * according to the display pan position in the content so that
         * it corresponds to the character that the user touched.
         *
         * [event] and [content] are owned by the caller and may
         * not be referenced after this method returns.
         *
         * NOTE: Since the display is updated asynchronously, there is a chance
         * that the actual content on the display when the user invoked
         * the command is different from [content].
         */
        fun onMappedInputEvent(event: BrailleInputEvent, content: Content)
    }

    internal val panOverflowListener: OnPanOverflowListener = panOverflowListenerArg
    internal val connectionStateChangeListener: Display.OnConnectionStateChangeListener =
            connectionStateChangeListenerArg
    internal val mappedInputEventListener: OnMappedInputEventListener =
            mappedInputEventListenerArg
    // Not final, because it is initialized in the handler thread.
    internal var display: Display? = null
    internal val displayHandler: DisplayHandler
    internal val callbackHandler: DisplayCallbackHandler
    private val handlerThread: HandlerThread
    internal val wakeLock: PowerManager.WakeLock
    internal val sharedPreferences: SharedPreferences

    // Read and written across threads: written on the callback thread
    /**
     * 跨线程共享状态的唯一来源（连接/模拟/暂停/运动模式/光标叠加）：
     * 原来是五个分散的 `@Volatile`，裁决时连读三个必然可能撕裂，现在一次取快照。
     */
    internal val runtimeState = MutableStateFlow(DisplayRuntimeState())

    internal val connected: Boolean get() = runtimeState.value.connected
    private val simulatedDisplay: Boolean get() = runtimeState.value.simulated
    private val frozen: Boolean get() = runtimeState.value.frozen
    private val motionMode: Boolean get() = runtimeState.value.motionMode
    internal val cursorDotsEnabled: Boolean get() = runtimeState.value.cursorDots
    /**
     * 当前方案是不是八点（计算机）盲文。覆盖层据此决定光标怎么标：
     * 八点加第 7、8 点，六点没有这两点，只能清空该格靠闪烁提示（见 [CursorOverlay]）。
     */
    internal val eightDotBrailleSelected: Boolean
        get() = translatorManager.isEightDotBrailleSelected()
    /**
     * Cursor position last passed to the translate method of the translator. We use this because
     * it is more reliable than the position maps inside contracted words. In the common case
     * where there is just one selection/focus on the display at the same time, this gives better
     * results. Otherwise, we fall back on the position map, whic is also used for keeping the pan
     * position.
     */
    internal var cursorPositionToTranslate = 0

    /**
     * 微信读书向上翻页后，等下一次内容落地时把盲文落到上一页最后一屏。
     * 由默认导航模式在横向翻页手势/滚动落定前设置；截止时间防止失败时污染后续页面。
     */
    @Volatile
    internal var pendingWeChatPrevEndUntil = 0L

    /**
     * 服务侧临时屏尾定位光标（绝对盲文格下标；-1 表示没有）。
     * 只画在送显的叠加副本上，不改译文、焦点和位置换算；下次按键或内容刷新即清掉。
     */
    internal var ephemeralEndCursorCell = -1

    internal var currentTranslationResult: TranslationResult = createEmptyTranslation(null)
    /** Display content without overlays for cursors, focus etc. */
    internal var brailleContent: ByteArray = ByteArray(0)
    /** Braille content, potentially with dots overlaid for cursors and focus. */
    internal var overlaidBrailleContent: ByteArray = brailleContent

    private var overlaysOn = false
    /** 点位回显的独立小闭环；构造在 [displayScope] 之后，跑同一条 display 线程。 */
    private val pressEcho: DisplayPressEcho
    /** 提示闪现：文案短暂顶替正文，细节都在 [DisplayMessageFlash]。 */
    private val messageFlash: DisplayMessageFlash
    internal lateinit var wrapStrategy: WrapStrategy
    internal val editingWrapStrategy: WrapStrategy = SimpleWrapStrategy()
    internal var preferredWrapStrategy: WrapStrategy = SimpleWrapStrategy()
    /** 段落阅读：由偏好文件加载，只在排版计算里使用，不改翻屏逻辑。 */
    @Volatile
    internal var readByParagraph: Boolean = true
    /** 段首双空方标记；仅在段落阅读打开时生效。 */
    @Volatile
    internal var paragraphStartMarker: Boolean = true
    internal var currentContent: Content = Content("")

    // Displayed content, already trimmed based on the display position.
    // Updated in updateDisplayedContent() and used in refresh().
    private var displayedBraille: ByteArray = ByteArray(0)
    private var displayedOverlaidBraille: ByteArray = ByteArray(0)
    private var displayedText: CharSequence = ""
    private var displayedBrailleToTextPositions: IntArray = IntArray(0)
    private var blinkNeeded = false
    /**
     * 刷新链路心跳：30 秒一轮；只在 content / ok / route / lastWrite 等数值
     * 变化时输出，空闲时最多 1 条/分钟，避免 256 KB 日志窗口被空转挤满。
     *
     * 计数与格式见 [DisplayRefreshStats]；上报线程仍在这里，且必须独立于刷新调度器。
     */
    private val TELEMETRY_INTERVAL_MS = 30_000L
    private val TELEMETRY_IDLE_BEAT_MS = 60_000L
    private val stats = DisplayRefreshStats()
    @Volatile
    private var lastTelemetryKey = ""
    @Volatile
    private var lastTelemetryBeatUptime = 0L
    /**
     * 刷新闸门：指纹去重 + 最小间隔限速。三个字段本来是一组（待发指纹、
     * 已送达指纹、已送达时刻），合成一个对象才不会读到互相矛盾的快照。
     */
    private val refreshGate = RefreshGate()
    /**
     * 独立守护线程上报：即使 DisplayManager 的 handler 线程卡死，这里仍会输出，
     * 日志里表现为某项计数不再增长，从而区分「上层不刷新」和「线程被卡住」。
     */
    private val telemetryRunning = AtomicBoolean(true)
    private val telemetryThread = Thread {
        while (telemetryRunning.get()) {
            try {
                Thread.sleep(TELEMETRY_INTERVAL_MS)
            } catch (e: InterruptedException) {
                break
            }
            // 心跳行也取同一份快照，避免日志把两次状态拼在一起。
            val snapshot = runtimeState.value
            val line = stats.describe(
                snapshot.connected, snapshot.frozen, snapshot.motionMode)
            val now = SystemClock.uptimeMillis()
            val changed = line != lastTelemetryKey
            val idleBeat = now - lastTelemetryBeatUptime >= TELEMETRY_IDLE_BEAT_MS
            if (changed || idleBeat) {
                LogUtils.i(this@DisplayManager, "%s", line)
                lastTelemetryKey = line
                lastTelemetryBeatUptime = now
            }
        }
    }.apply {
        isDaemon = true
        name = "DisplayStats"
        start()
    }
    /**
     * 选区/光标覆盖到的盲文格下标，每次重算覆盖点前清空。
     *
     * 只有它们参与闪烁判定：焦点标记不该闪（详见 [BlinkPolicy]）。
     */
    internal val selectionCells = HashSet<Int>()

    /** Idle time after which the display is cleared; 0 disables idle clearing. */
    @Volatile
    internal var mIdleClearTimeoutMs = 3 * 60 * 1000L
    /** Whether pausing the display also clears it. */
    @Volatile
    internal var mPauseClear = true

    /**
     * 三个定时器都跑在 display HandlerThread 的 looper 上（拿 `handlerThread.looper`
     * 当协程调度器），取消即 `cancel()`，不再依赖消息队列里的自续 `Runnable`。
     */
    internal val displayScope: CoroutineScope
    /** 空闲清屏：安静满 mIdleClearTimeoutMs 后清屏，之后按同一间隔继续清。 */
    internal val idleClearTimer: RepeatingTimer
    /** 运动模式去抖：滚动停下 MOTION_MODE_DEBOUNCE_MS 后补一次刷新。 */
    private val motionDebouncer: Debouncer
    /** 光标闪烁：延迟一次后执行，动作内部（doRefresh）再排下一次。 */
    private val pulseTimer: OneShotTimer

    /**
     * 用户自定义的「原始命令码 → 目标命令码」映射，默认空表（全部保持出厂行为）。
     * 设置页写入偏好后由 [onSharedPreferenceChanged] 原子替换，读写分属不同线程，
     * 因此用 AtomicReference 保证可见性；表本身是不可变 Map，构造完不再修改。
     */
    private val customKeyMap = AtomicReference<Map<Int, Int>>(emptyMap())

    init {
        translatorManager.addOnTablesChangedListener(this)
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock =
            pm.newWakeLock(
                PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE, "BrailleBack")
        handlerThread =
            object : HandlerThread("DisplayManager") {
                override fun onLooperPrepared() {
                    display = OverlayDisplay(context, DisplayClient(context))
                    display?.setOnConnectionStateChangeListener(this@DisplayManager)
                    display?.setOnInputEventListener(this@DisplayManager)
                }
            }
        handlerThread.start()
        val displayLooper = handlerThread.looper
        // 协程调度器直接绑在 display HandlerThread 上：delay、取消、消息处理
        // 共享同一个 looper，先后顺序与原来的 postDelayed 完全一致。
        displayScope = CoroutineScope(
            SupervisorJob() + Handler(displayLooper).asCoroutineDispatcher()
        )
        idleClearTimer = RepeatingTimer(displayScope)
        motionDebouncer = Debouncer(displayScope)
        pulseTimer = OneShotTimer(displayScope)
        pressEcho = DisplayPressEcho(displayScope, { display }, { connected && !frozen }, { refresh() })
        messageFlash = DisplayMessageFlash(
            displayScope, { getNumTextCells() },
            { text -> translatorManager.getTranslator()?.translate(text, text.length)?.cells },
            { cells -> display?.displayDots(cells, "", null) },
            { refresh() })
        displayHandler = DisplayHandler(displayLooper)
        callbackHandler = DisplayCallbackHandler(this)

        sharedPreferences = SettingsStore.get(context)
        sharedPreferences.registerOnSharedPreferenceChangeListener(this)
        updateWrapStrategyFromPreferences()
        reloadCustomKeyMap()
    }

    fun shutdown() {
        sharedPreferences.unregisterOnSharedPreferenceChangeListener(this)
        telemetryRunning.set(false)
        telemetryThread.interrupt()
        // 先停定时器，避免 looper 退出后再有 delay 唤醒。
        displayScope.cancel()
        displayHandler.stop()
        // Discard callbacks that were queued before shutdown.
        callbackHandler.removeCallbacksAndMessages(null)
        // Block on display shutdown. We need to make sure this finishes before
        // we can consider DisplayManager to be shut down.
        try {
            handlerThread.join(1000 /* milis */)
        } catch (e: InterruptedException) {
            LogUtils.log(this, Log.WARN,
                    "Display handler shutdown interrupted")
        }
        translatorManager.removeOnTablesChangedListener(this)
    }

    /**
     * Asynchronously updates the display to reflect [content].
     * [content] must not be modified after this function is called, and
     * will eventually be recycled by the display manager.
     */
    fun setContent(content: Content?) {
        if (content == null) {
            throw NullPointerException("content can't be null")
        }
        if (content.getText() == null) {
            throw NullPointerException("content text is null")
        }
        displayHandler.setContent(content)
    }

    /** Returns true if the current display is simulated. */
    fun isSimulatedDisplay(): Boolean {
        return simulatedDisplay
    }

    override fun onConnectionStateChanged(state: Int) {
        if (state == Display.STATE_CONNECTED) {
            runtimeState.update { it.copy(connected = true) }
            sendEmptyCommand("connect")
            displayHandler.retranslate()
            resetIdleTimer()
        } else {
            sendEmptyCommand("disconnect")
            runtimeState.update { it.copy(connected = false) }
            idleClearTimer.cancel()
        }
        runtimeState.update { it.copy(simulated = display?.isSimulated ?: false) }
        callbackHandler.onConnectionStateChanged(state)
    }

    // CONTRIBUTING 4.2 将 DisplayManager 内部逻辑列为禁改区：这里是按键分发汇聚点，
    // 守卫顺序与 when 分支顺序直接决定按键手感，不为 detekt 拆散而改变优先级。
    @Suppress("CyclomaticComplexMethod")
    override fun onInputEvent(event: BrailleInputEvent) {
        // 应用内界面独占期间不处理按键：设备按键是广播的，另一份已经在
        // 那边处理过，这里再跑一次会重复翻页甚至误触控件。
        if (hostOwned) {
            return
        }
        // 自家阅读器前台时，按键统一交给阅读器自己处理：哪怕当前是未翻译的
        // 汉字原文（服务负责按焦点铺显，没有独占输出），服务侧也不能抢键去
        // 按旧内容翻屏，否则阅读器的上一段/下一段/行首页尾按键会被吞掉。
        if (BrailleBackService.isReaderForeground()) {
            return
        }
        // 按键试听（帮助页）：界面只要按键的名字，不要按键的动作。
        // 输出照常刷新，用户还能摸到屏幕内容。
        if (inputSuppressed) {
            return
        }
        keepAwake()
        resetIdleTimer()
        // 提示挡着正文时，带屏上位置的命令（路由键）这一下只用来收起提示：
        // 照屏上位置去点会点到用户此刻看不见的东西。其余命令照常执行。
        if (messageFlash.dismissIfActive()
                && BrailleInputEvent.argumentType(event.command)
                    == BrailleInputEvent.ARGUMENT_POSITION) {
            return
        }
        LogUtils.log(this, Log.VERBOSE, "InputEvent: %s", event)
        // 自定义按键映射必须发生在所有分发之前：panLeft/panRight 在本类内被本地拦截，
        // sendMappedEvent 还会对带位置参数的命令做坐标换算，晚一步都会走错分支。
        // 这里是 brltty/JNI 主路径的输入事件汇聚点。
        val effectiveEvent = applyCustomKeyMap(event) ?: return
        clearEphemeralEndCursorIfNeeded(effectiveEvent.command)
        // 正文可编辑且输入法展开时，K1/K3 归输入法用于光标与候选词。
        val editingWithIme =
            currentContent.isEditable() && context.imeNavigationMode?.isImeOpen() == true
        // 微信读书里不再按机型/键名限制：任何点显器的标准上一行/下一行都能翻屏。
        // 其他应用仍沿用原机型判定（PanLineKeyGate），避免改动别的软件里的习惯。
        val currentPackageName = currentContent.contentPackageName()
            ?: context.rootInActiveWindow?.packageName?.toString()
        val weChatLinePan = shouldPanWeChatLineKey(currentPackageName, editingWithIme)
        val metecLineKeysPan =
            panLineKeyGate.shouldPan(display?.displayProperties, editingWithIme)
        val weChatParagraphEdgePageTurn = shouldPageTurnWeChatParagraphEdge(
            currentPackageName, editingWithIme, metecLineKeysPan)
        val lineKeysPan = metecLineKeysPan || weChatLinePan
        // We're called from within the handler thread, so we forward
        // the call only if we are going to invoke the user's callback.
        when (effectiveEvent.command) {
            BrailleInputEvent.CMD_NAV_PAN_LEFT -> panLeft()
            BrailleInputEvent.CMD_NAV_PAN_RIGHT -> panRight()
            // K1/K3（本机上报为上一行/下一行，code=1/2）在服务侧就地翻屏，
            // 不下发给导航模式。做法与用户版 brailleback 一致：
            //   用户版 DisplayManager.onInputEvent 把这两个命令直接接到 panLeft/panRight。
            // 不下发的原因：DefaultNavigationMode 里 lineNext 等于「向右平移一屏直到溢出」，
            // 在长正文里按一下就直接触发 overflow → 跳到下一个可聚焦节点（换到另一条消息），
            // 用户看到的是「按 K3 焦点跑了」，而不是往下看内容。
            // 走到本类的 panLeft/panRight 后，一按 = 整行（整屏）上下翻；
            // 只有翻到头、真的没有更多内容时才回调 overflow，才会换焦点。
            // 例外：正在盲文输入法里编辑正文时不拦，交回导航模式做光标/候选词移动，
            // 否则打字时这两个键就没法选候选、挪光标了。
            BrailleInputEvent.CMD_NAV_LINE_PREVIOUS ->
                if (lineKeysPan) panLeft() else sendMappedEvent(effectiveEvent)
            BrailleInputEvent.CMD_NAV_LINE_NEXT ->
                if (lineKeysPan) panRight() else sendMappedEvent(effectiveEvent)
            // K1+K3 / K1+K2+K3 跳当前这一页内容的开头/结尾。
            // 只在本地当前内容里平移，不翻页、不跳整本书。
            BrailleInputEvent.CMD_NAV_TOP ->
                if (metecLineKeysPan && wrapStrategy.panToContentStart()) {
                    updateDisplayedContent()
                } else {
                    sendMappedEvent(effectiveEvent)
                }
            BrailleInputEvent.CMD_NAV_BOTTOM ->
                if (metecLineKeysPan && wrapStrategy.panToContentEnd()) {
                    updateDisplayedContent()
                } else {
                    sendMappedEvent(effectiveEvent)
                }
            // 段落跳转优先按当前盲文内容里的真实段落边界就地平移。
            // 微信读书对无障碍“按段落移动”动作返回成功却只挪一小段，
            // 交给导航模式就会跳不完整；只有当前内容没有多段结构、
            // 或已经到首/尾段时才交回导航模式兜底。
            BrailleInputEvent.CMD_NAV_PARAGRAPH_PREVIOUS ->
                if (metecLineKeysPan && panToPreviousParagraph()) {
                    updateDisplayedContent()
                } else if (weChatParagraphEdgePageTurn) {
                    LogUtils.event("DisplayManager", "WeChat paragraph edge: turn previous page")
                    callbackHandler.onPanLeftOverflow()
                } else {
                    sendMappedEvent(effectiveEvent)
                }
            BrailleInputEvent.CMD_NAV_PARAGRAPH_NEXT ->
                if (metecLineKeysPan && panToNextParagraph()) {
                    updateDisplayedContent()
                } else if (weChatParagraphEdgePageTurn) {
                    LogUtils.event("DisplayManager", "WeChat paragraph edge: turn next page")
                    callbackHandler.onPanRightOverflow()
                } else {
                    sendMappedEvent(effectiveEvent)
                }
            // 状态键行首/行尾：本地按原文换行切出的逻辑行跳转，
            // 不依赖阅读 App 是否实现无障碍行首/行尾动作。
            BrailleInputEvent.CMD_NAV_LINE_START ->
                if (metecLineKeysPan && panToLineStart()) {
                    updateDisplayedContent()
                } else {
                    sendMappedEvent(effectiveEvent)
                }
            BrailleInputEvent.CMD_NAV_LINE_END ->
                if (metecLineKeysPan && panToLineEnd()) {
                    updateDisplayedContent()
                } else {
                    sendMappedEvent(effectiveEvent)
                }
            else -> sendMappedEvent(effectiveEvent)
        }
    }

    /** 这两个键要不要在服务侧就地翻屏，判定逻辑见 [PanLineKeyGate]。 */
    private val panLineKeyGate = PanLineKeyGate()

    /** 当前正文里能按段落跳时，跳到上一段的段首。 */
    private fun panToPreviousParagraph(): Boolean {
        if (!wrapStrategy.hasParagraphNavigation()) {
            return false
        }
        return wrapStrategy.panToPreviousParagraph()
    }

    /** 当前正文里能按段落跳时，跳到下一段的段首。 */
    private fun panToNextParagraph(): Boolean {
        if (!wrapStrategy.hasParagraphNavigation()) {
            return false
        }
        return wrapStrategy.panToNextParagraph()
    }

    private fun panToLineStart(): Boolean {
        if (!wrapStrategy.hasLineNavigation()) {
            return false
        }
        return wrapStrategy.panToLineStart()
    }

    private fun panToLineEnd(): Boolean {
        if (!wrapStrategy.hasLineNavigation()) {
            return false
        }
        return wrapStrategy.panToLineEnd()
    }

    /** 单层查表替换命令码；白名单保证源命令不带位置/点位参数，argument 原样保留。 */
    private fun applyCustomKeyMap(event: BrailleInputEvent): BrailleInputEvent? {
        val target = customKeyMap.get()[event.command] ?: return event
        if (target == BrailleInputEvent.CMD_NONE) {
            // 用户把该按键设为「无动作」：整个事件在这里被吞掉，不反馈、不分发。
            // 静默是刻意的——抱怨「这个键太难按」的用户要的正是「按了当没按」。
            LogUtils.log(this, Log.VERBOSE, "CustomKeyMap: %d -> no action", event.command)
            return null
        }
        if (target == event.command) {
            return event
        }
        LogUtils.log(this, Log.VERBOSE, "CustomKeyMap: %d -> %d", event.command, target)
        return BrailleInputEvent(target, event.argument, event.eventTime)
    }

    /** 从 SharedPreferences 重建运行时表；坏数据由纯逻辑层静默过滤。 */
    private fun reloadCustomKeyMap() {
        customKeyMap.set(CustomKeyMapStore.runtimeMap(context))
    }

    override fun onTablesChanged() {
        displayHandler.retranslate()
    }

    internal inner class DisplayHandler(looper: Looper) : Handler(looper) {
        /**
         * 待处理的内容。setContent 由调用方线程进入，消息在 display handler
         * 线程消费，所以用原子引用而不是普通字段。窗口内只保留最后一帧。
         */
        private val pendingContent = AtomicReference<Content?>(null)
        /** 是否已有一个 MSG_SET_CONTENT 在队列里等待消费。 */
        private val coalescePending = AtomicBoolean(false)

        fun setContent(content: Content) {
            val superseded = pendingContent.getAndSet(content)
            if (superseded != null) {
                // 定时器已在跑，只换内容、不重置定时器：事件洪流下首帧
                // 延迟上限恒为 CONTENT_MIN_INTERVAL_MILLIS，不会永远轮不到。
                stats.onCoalesced()
                // 被替换掉的那帧不会再显示，它的节点引用必须归还。
                callbackHandler.recycleContent(superseded)
                return
            }
            if (!coalescePending.compareAndSet(false, true)) {
                return
            }
            // 距上次真正刷屏已够久就立即显示，密集时顺延到最小间隔。
            val elapsed = SystemClock.uptimeMillis() - refreshGate.lastDeliveredAt()
            val delay = (CONTENT_MIN_INTERVAL_MILLIS - elapsed).coerceAtLeast(0)
            sendEmptyMessageDelayed(MSG_SET_CONTENT, delay)
        }

        fun retranslate() {
            sendEmptyMessage(MSG_RETRANSLATE)
        }

        fun schedulePulse() {
            // 一次只排一次：闪一下 → 重画 → doRefresh 再决定要不要排下一次。
            pulseTimer.schedule(if (overlaysOn) BLINK_ON_MILLIS else BLINK_OFF_MILLIS) {
                overlaysOn = !overlaysOn
                refresh()
            }
        }

        fun cancelPulse() {
            pulseTimer.cancel()
            overlaysOn = true
        }

        fun stop() {
            sendEmptyMessage(MSG_STOP)
        }

        override fun handleMessage(msg: Message) {
            when (msg.what) {
                MSG_SET_CONTENT -> {
                    coalescePending.set(false)
                    val content = pendingContent.getAndSet(null)
                    if (content != null) {
                        handleSetContent(content)
                    }
                }
                MSG_RETRANSLATE -> handleRetranslate()
                MSG_STOP -> handleStop()
                else -> {
                    // Fall out.
                }
            }
        }

        private fun handleSetContent(content: Content) {
            stats.onContent()
            val fingerprint = contentFingerprint(content)
            if (refreshGate.isDuplicateOfLast(fingerprint)) {
                // 文本、选区、焦点、平移策略全都没变：这只是窗口重绘触发的
                // 重复下发，重新翻译并整屏重推会让点显器白白闪一次。
                stats.onIdentical()
                callbackHandler.recycleContent(content)
                return
            }
            val showPrevPageEnd = consumeWeChatPrevPageEndFor(content)
            refreshGate.markPending(fingerprint)
            ephemeralEndCursorCell = -1
            val oldContent = currentContent
            currentContent = content
            updateWrapStrategy()

            cursorPositionToTranslate = findCursorPosition(content)
            val oldTranslationResult = currentTranslationResult
            val oldDisplayStart = wrapStrategy.getDisplayStart()
            translateCurrentContent()
            cancelPulse()
            // Adjust the pan position according to the panning strategy.
            // Setting the position to -1 below means that the cursor position
            // returned by markCursor() will be used instead; if the pan
            // position is >= 0, then the cursor position will be ignored.
            // If the pan position is -1 and the cursor position is also -1
            // (no cursor), then the wrap strategy will reset the display to the
            // beginning of the line.
            var panPosition = -1
            when (content.getPanStrategy()) {
                Content.PAN_RESET -> panPosition = 0
                Content.PAN_KEEP -> {
                    // We don't align the display position to the size of
                    // the display in this case so that content doesn't
                    // jump around on the dipslay if content before the
                    // current display position changes size.
                    panPosition =
                        findMatchingPanPosition(
                            oldContent,
                            content,
                            oldTranslationResult,
                            currentTranslationResult,
                            oldDisplayStart)
                }
                Content.PAN_CURSOR -> {
                }
                else -> LogUtils.log(this@DisplayHandler, Log.ERROR,
                    "Unknown pan strategy: %d", content.getPanStrategy())
            }
            val cursorPosition = markCursor()
            if (showPrevPageEnd) {
                // 微信读书向上翻页后，用户要的是上一页的最后一屏，不是页首。
                // 铺到页尾后再按同一套「排满停末字、没满停字后空方」规则放定位光标。
                wrapStrategy.panToContentEnd()
                ephemeralEndCursorCell = screenEndCursorCell(
                    brailleContent,
                    wrapStrategy.getDisplayStart(),
                    wrapStrategy.getDisplayEnd(),
                    getNumTextCells())
            } else if (panPosition >= 0) {
                wrapStrategy.panTo(panPosition, false)
            } else {
                wrapStrategy.panTo(cursorPosition, true)
            }
            updateDisplayedContent()
            // Have the callback handler recycle the old content so that
            // the thread in which the callbck handler is running is the
            // only thread modifying it.  It is safe for the callback
            // thread to recycle the event when it receives this message
            // because the display handler thread will not send any more
            // input event containing this content and the events that
            // have already been sent will be processed by trhe callback
            // thread before the recycle message arrives because of the
            // guaranteed ordering of message handling.
            callbackHandler.recycleContent(oldContent)
        }

        private fun handleRetranslate() {
            stats.onRetranslate()
            ephemeralEndCursorCell = -1
            val oldTextPosition =
                displayToTextPosition(
                    currentTranslationResult, cursorPositionToTranslate,
                    wrapStrategy.getDisplayStart())
            translateCurrentContent()
            val panPosition =
                textToDisplayPosition(
                    currentTranslationResult, cursorPositionToTranslate, oldTextPosition)
            val cursorPosition = markCursor()
            if (panPosition >= 0) {
                wrapStrategy.panTo(panPosition, false)
            } else {
                wrapStrategy.panTo(cursorPosition, true)
            }
            cancelPulse()
            updateDisplayedContent()
        }

        private fun handleStop() {
            // 合并窗口里还没处理的那一帧也要归还，不能随 handler 一起丢弃。
            val pending = pendingContent.getAndSet(null)
            if (pending != null) {
                callbackHandler.recycleContent(pending)
            }
            display?.shutdown()
            handlerThread.quit()
        }
    }

    private fun translateCurrentContent() {
        // Use the current translator, whether contracted or uncontracted, for
        // editing text, but instruct contracted translaters to uncontract
        // the braille for the word under the cursor.
        val translator = translatorManager.getTranslator()
        var translation =
            currentContent.translateWithVerbatimBraille(
                translator, cursorPositionToTranslate,
                uncontractBrailleAtCursor(currentContent))

        val numTextCells = getNumTextCells()
        val paragraphReading = readByParagraph
        val paragraphMarker = paragraphReading && paragraphStartMarker
        if (currentContent.isParagraphIndent()
            && paragraphMarker
            && numTextCells > ParagraphIndent.INDENT_CELLS
        ) {
            // 段首空两方。缩进必须加在翻译之后：一个汉字最终占几方由盲文
            // 表决定（现行盲文一字一方，双拼两方），在原文里插空格不能
            // 保证正好是两方空白。
            translation = ParagraphIndent.apply(
                currentContent.getText(),
                translation,
                currentContent.isFirstParagraphIndent())
        }
        if (currentContent.isHeading()) {
            // 标题排版：三级及以前按显示区实际方数居中；三级以下（（一）/1.
            // 这类）按国标抬头 2 方、不居中，级别由 HeadingRules 的文字规则定
            // （Android 不暴露 heading level）。
            translation = HeadingLayout.layout(
                translation, numTextCells, currentContent.getHeadingLevel())
        }

        currentTranslationResult = translation
        wrapStrategy.setParagraphMode(paragraphReading, paragraphMarker)
        wrapStrategy.setContent(currentContent, currentTranslationResult, numTextCells)
        brailleContent = currentTranslationResult.cells
        overlaidBrailleContent = brailleContent
    }

    internal fun updateDisplayedContent() {
        if (!connected) {
            return
        }

        val displayStart = wrapStrategy.getDisplayStart()
        val displayEnd = wrapStrategy.getDisplayEnd()
        if (displayEnd < displayStart) {
            return
        }
        val standardLength = displayEnd - displayStart
        val ephemeral = ephemeralEndCursorCell
        val appendEphemeral = ephemeral == displayEnd &&
            ephemeral >= displayStart &&
            standardLength < getNumTextCells()
        val extraCell = if (appendEphemeral) 1 else 0
        val totalLength = standardLength + extraCell

        // Compute equivalent text and mapping.
        val brailleToTextPositions = currentTranslationResult.brailleToTextPositions
        val textLeft = if (displayStart >= brailleToTextPositions.size) {
            0
        } else {
            brailleToTextPositions[displayStart]
        }
        // 内容可能已被清空：没有文本就不做这次位置换算，直接放弃这一帧，
        // 以前这里用非空断言，会让刷新线程整个抛出去。
        val contentText = currentContent.getText() ?: return
        var textRight =
            if (displayEnd >= brailleToTextPositions.size) {
                contentText.length
            } else {
                brailleToTextPositions[displayEnd]
            }
        // TODO: Prevent out of order brailleToTextPositions.
        if (textRight < textLeft) {
            textRight = textLeft
        }
        val newText = StringBuilder(contentText.subSequence(textLeft, textRight))
        val trimmedBrailleToTextPositions = IntArray(totalLength)
        for (i in 0 until standardLength) {
            if (displayStart + i < brailleToTextPositions.size) {
                trimmedBrailleToTextPositions[i] =
                        brailleToTextPositions[displayStart + i] - textLeft
            } else {
                trimmedBrailleToTextPositions[i] = newText.length
                newText.append(' ')
            }
        }
        if (extraCell == 1) {
            trimmedBrailleToTextPositions[standardLength] = newText.length
            newText.append(' ')
        }

        // Store all data needed by refresh().
        val displayedBase = ByteArray(totalLength)
        if (standardLength > 0) {
            System.arraycopy(brailleContent, displayStart, displayedBase, 0, standardLength)
        }
        val displayedOverlaid = ByteArray(totalLength)
        if (brailleContent !== overlaidBrailleContent) {
            System.arraycopy(
                overlaidBrailleContent, displayStart, displayedOverlaid, 0, standardLength)
        } else {
            System.arraycopy(displayedBase, 0, displayedOverlaid, 0, totalLength)
        }
        var ephemeralVisible = false
        val ephemeralLocal = ephemeral - displayStart
        if (ephemeral >= displayStart && ephemeralLocal < totalLength && cursorDotsEnabled) {
            displayedOverlaid[ephemeralLocal] =
                CursorOverlay.cell(displayedOverlaid[ephemeralLocal], eightDotBrailleSelected)
            ephemeralVisible = true
        }
        displayedBraille = displayedBase
        displayedOverlaidBraille = displayedOverlaid
        displayedText = newText.toString()
        displayedBrailleToTextPositions = trimmedBrailleToTextPositions
        blinkNeeded = blinkNeeded() || ephemeralVisible

        refresh()
    }

    /** Sets the idle clear timeout; 0 disables idle clearing. */
    fun setIdleClearTimeoutMs(timeoutMs: Long) {
        displayHandler.post {
            mIdleClearTimeoutMs = timeoutMs
            // restart 内部对 <= 0 直接跳过，等于关闭空闲清屏。
            resetIdleTimer()
        }
    }

    /** Sets whether pausing the display also clears it. */
    fun setPauseClear(pauseClear: Boolean) {
        displayHandler.post {
            mPauseClear = pauseClear
        }
    }

    /** Posts an empty (blank) command to clear the display. */
    fun sendEmptyCommand(reason: String = "explicit") {
        displayHandler.post {
            doSendEmptyCommand(reason)
        }
    }

    /** 点位回显的唯一入口；叠加与超时还原的细节都在 [DisplayPressEcho]。 */
    fun showPressedDots(dots: Int) = pressEcho.show(dots)

    /** 把一句提示闪现到点显器上；未连接、被暂停或被应用内界面独占时拒绝（返回 false）。 */
    fun showMessage(
        text: CharSequence,
        durationMillis: Long = DisplayMessageFlash.FLASH_MILLIS,
    ): Boolean {
        val state = runtimeState.value
        if (!state.connected || state.frozen || hostOwned) {
            return false
        }
        val shown = messageFlash.show(text, durationMillis)
        // 只记长度不记正文：提示里可能带书名/文件名，没必要落到日志里。
        LogUtils.event("DisplayManager", "show-message shown=%s len=%d", shown, text.length)
        return shown
    }

    /**
     * Pauses or resumes the display output. While paused, the current content
     * stays on the display and updates are suppressed until resumed.
     */
    fun setFrozen(frozen: Boolean, clear: Boolean = mPauseClear) {
        LogUtils.event("DisplayManager", "set-frozen frozen=%s clear=%s", frozen, clear)
        displayHandler.post {
            runtimeState.update { it.copy(frozen = frozen) }
            if (frozen) {
                if (clear) {
                    // Paused: clear the display.
                    doSendEmptyCommand("pause")
                }
            } else {
                refresh()
            }
        }
    }

    /**
     * 应用内界面（阅读器等）独占点显器期间为 true。开关在 DisplayManagerHost.kt。
     *
     * 与 [setFrozen] 的分工：冻结只压输出，输入照旧分发。设备按键是广播给
     * 所有客户端的（DisplayService.broadcastInputEvent），阅读器和服务侧会
     * 同时收到同一个键，服务侧还会白跑一遍导航，非仅盲文模式下甚至去
     * performAction 误触控件。独占期把输入直接吞掉，一个键只由一个模块处理。
     */
    @Volatile
    internal var hostOwned = false

    /** 按键试听期间只吞输入：帮助页要按键名字，不要按键动作。 */
    @Volatile
    internal var inputSuppressed = false

    /**
     * 请求按当前焦点重画一帧。
     *
     * 用在「本应用把屏清空了，但之后没有焦点事件触发刷新」的场合：从阅读器
     * 退回书架时服务侧刚交还、屏又被清成空方，不主动补一帧就一直空着，
     * 直到用户滑一下屏幕。
     */
    internal fun requestRefresh(delayMillis: Long = 0L) {
        displayScope.launch {
            if (delayMillis > 0) {
                delay(delayMillis)
            }
            refresh()
        }
    }

    /**
     * Toggles the paused state. Returns `true` if the display is now
     * paused.
     */
    fun toggleFrozen(): Boolean {
        val nowFrozen = !frozen
        setFrozen(nowFrozen)
        return nowFrozen
    }

    /**
     * Toggles the braille display's Bluetooth connection. If a display is
     * currently connected, requests a disconnect; otherwise requests a
     * (re)connect. Intended to be bound to a customizable volume-key gesture.
     * The request is posted to the display handler thread, where the current
     * connection state is read.
     */
    fun toggleBluetoothConnection() {
        displayHandler.post {
            if (connected) {
                display?.disconnect()
            } else {
                display?.poll()
            }
        }
    }

    /** Returns `true` if a braille display is currently connected. */
    fun isDisplayConnected(): Boolean {
        return connected
    }

    /**
     * Sets whether motion mode is enabled. When enabled, display refreshes
     * are coalesced while the user scrolls rapidly: updates are deferred and
     * the display is refreshed once shortly after the scrolling stops.
     */
    fun setMotionMode(motionMode: Boolean) {
        displayHandler.post {
            if (this.motionMode == motionMode) {
                return@post
            }
            runtimeState.update { it.copy(motionMode = motionMode) }
            if (!this.motionMode) {
                // Apply any deferred content immediately.
                motionDebouncer.cancel()
                refresh()
            }
        }
    }

    /**
     * 设置是否在盲文格上叠加光标点（第 7、8 点）。
     *
     * 关闭后不再加任何额外点位，也不闪烁；光标位置仍用于自动平移，
     * 编辑长文本时视野照样跟着走。
     */
    fun setCursorDotsEnabled(enabled: Boolean) {
        displayHandler.post {
            if (cursorDotsEnabled == enabled) {
                return@post
            }
            runtimeState.update { it.copy(cursorDots = enabled) }
            displayHandler.retranslate()
        }
    }

    internal fun refresh() {
        // 一次取快照：三个条件必须来自同一时刻，否则「刚连上但读到旧的冻结标记」
        // 会算出一个当次并不成立的决定。
        when (val decision = runtimeState.value.refreshDecision()) {
            RefreshDecision.Send -> doRefresh()
            is RefreshDecision.Blocked -> {
                stats.onBlocked(decision.reason)
                if (decision.reason == RefreshBlock.MOTION) {
                    // Coalesce rapid updates: refresh once after scrolling settles.
                    motionDebouncer.schedule(MOTION_MODE_DEBOUNCE_MS) {
                        // 滚动停下后再补一次：与原来的去抖 Runnable 同条件。
                        val snapshot = runtimeState.value
                        if (snapshot.connected && !snapshot.frozen) {
                            doRefresh()
                        }
                    }
                }
            }
        }
    }

    private fun doRefresh() {
        resetIdleTimer()
        // 提示闪现期间刷新一律重画提示：触发提示的动作本身常会连带改一次屏，
        // 不压住的话提示一帧都留不下。正文指纹不转正，提示结束后照常补发。
        messageFlash.overlay()?.let { cells ->
            LogUtils.event("DisplayManager", "message-flash cells=%d zero=%s",
                cells.size, cells.all { it.toInt() == 0 })
            display?.displayDots(cells, "", null)
            return
        }
        // 不闪的时候必须发叠加版：pulse 可能正停在 overlaysOn=false 那一刻，
        // 取消闪烁后沿用 false，焦点/选区点会凭空消失到下次内容变化
        val toDisplay =
            if (BlinkPolicy.showOverlays(blinkNeeded, overlaysOn)) {
                displayedOverlaidBraille
            } else {
                displayedBraille
            }
        if (isBlankBrailleFrame(toDisplay) && stats.lastCells() > 0) {
            // 空数组或全零帧都会被编码成一整屏空白（微信读书会偶发 3 方全零帧），
            // 点显器先清屏再画，看起来就是闪一下。焦点在两个节点之间切换时会短暂下发空内容，
            // 此时保持原屏更稳。
            LogUtils.event("DisplayManager", "empty-frame suppressed incoming=%d cells=%d",
                toDisplay.size, stats.lastCells())
            stats.onEmpty()
            return
        }
        stats.onRefreshOk(toDisplay.size, toDisplay.contentHashCode())
        // 服务侧正文每次真写硬件都留一条：和阅读器帧、清屏帧按时间排在一起。
        LogUtils.event("DisplayManager", "text-write cells=%d hash=%08X zero=%s",
            toDisplay.size, toDisplay.contentHashCode(),
            toDisplay.all { it.toInt() == 0 })
        display?.displayDots(toDisplay, displayedText, displayedBrailleToTextPositions)
        // 时刻与指纹一起转正：只有真的送达点显器，重复下发才允许被丢弃。
        refreshGate.onDelivered(SystemClock.uptimeMillis())
        if (blinkNeeded) {
            displayHandler.schedulePulse()
        } else {
            displayHandler.cancelPulse()
        }
    }

    override fun onSharedPreferenceChanged(sharedPreferencesArg: SharedPreferences?, key: String?) {
        val wordWrapPrefKey = context.getString(R.string.pref_braille_word_wrap_key)
        val paragraphReadPrefKey = context.getString(R.string.pref_read_by_paragraph_key)
        val paragraphMarkerPrefKey = context.getString(R.string.pref_paragraph_start_marker_key)
        if (key != null && (key == wordWrapPrefKey
                || key == paragraphReadPrefKey
                || key == paragraphMarkerPrefKey)) {
            updateWrapStrategyFromPreferences()
        }
        if (key != null && key == CustomKeyMapStore.preferenceKey(context)) {
            // 设置页保存后立即生效，无需重启无障碍服务或重连点显器。
            reloadCustomKeyMap()
        }
    }

    companion object {
        private const val BLINK_OFF_MILLIS: Long = 800
        private const val BLINK_ON_MILLIS: Long = 600

        private const val MOTION_MODE_DEBOUNCE_MS: Long = 350

        /**
         * 两次整屏刷新之间的最小间隔。
         *
         * 无障碍框架在桌面重绘、快速滚动时会连续下发内容，实测峰值约
         * 5.6 帧/秒，逐帧整屏重推会让点显器持续闪烁。这里只对「密集」
         * 情况生效：距上次刷新已超过该间隔的内容立即显示（单次焦点变化
         * 零延迟），密集时把上限压到约 4 帧/秒。因为定时器只在没有待
         * 处理内容时启动，事件洪流下延迟也不会超过该间隔。
         */
        private const val CONTENT_MIN_INTERVAL_MILLIS: Long = 250

        private const val MSG_SET_CONTENT = 1
        private const val MSG_RETRANSLATE = 2
        private const val MSG_STOP = 3
    }
}
/**
 * 交还点显器后等多久再按焦点重画（毫秒）。
 *
 * 取 150 是为了让 onPause 之后的前台 Activity 先完成一次布局与焦点分配；
 * 再短容易读到失效节点，再长用户会觉得回到列表后屏是空的。
 */
internal const val HOST_RELEASE_REFRESH_DELAY_MILLIS = 150L

/** 空数组或全零格都算空白帧：写下去会清掉点显器上已有内容。 */
internal fun isBlankBrailleFrame(cells: ByteArray): Boolean =
    cells.isEmpty() || cells.all { it.toInt() == 0 }
