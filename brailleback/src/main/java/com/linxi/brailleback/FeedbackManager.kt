/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import android.content.Context
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import com.linxi.brailleback.sound.SoundEvent
import com.linxi.brailleback.sound.SoundSchemeManager
import com.googlecode.eyesfree.utils.FeedbackController

/**
 * Provides 'out of band feedback', that is feedback that is typically
 * not output on the braille display and that doesn't come from the UI itself.
 * Examples include error beeps and other earcons (Kotlin 版).
 *
 * Earcons are driven by the built-in [SoundSchemeManager], so users can
 * enable/disable earcons and adjust the earcon volume. (Custom schemes were
 * removed.)
 *
 * Note that feedback that is not specific to braille navigation is handled by
 * other accessibility services.
 */
class FeedbackManager(context: Context) {

    private val mContext: Context = context
    private val mFeedbackController: FeedbackController
    private val mSchemeManager: SoundSchemeManager

    /**
     * 最近提示的文案历史。
     *
     * 反馈本身大多是耳标，响一声就过去了；这里同时留一份文案，让用户能事后
     * 主动回看「刚才到底发生了什么」（见 [formatMessageHistory]）。
     */
    private val messageLog = FeedbackMessageLog()

    /**
     * 公告同时上点显器的那条通道；由服务装配时接上，没有点显器管理器时为空。
     *
     * 只用点显器、不开读屏的用户，以前对「已复制」这类结果毫无感知。接上之后
     * [announce] 的每一句话都会在屏上短暂出现。
     */
    var displayAnnouncer: ((CharSequence) -> Boolean)? = null

    init {
        mFeedbackController = FeedbackController(context)
        mSchemeManager = SoundSchemeManager.getInstance(context)
        applyGlobalSoundState()
        for (resId in LEGACY_RESOURCE_IDS) {
            if (resId > 0) {
                mFeedbackController.preloadSound(resId)
            }
        }
    }

    /** Re-applies the master switch and volume to the underlying controller. */
    fun applyGlobalSoundState() {
        mFeedbackController.setAuditoryEnabled(mSchemeManager.isEnabled())
        mFeedbackController.setVolume(mSchemeManager.getVolume())
    }

    fun emitFeedback(type: Int) {
        if (type < 0 || TYPE_TO_EVENT.size <= type) {
            return
        }
        recordMessage(type)
        // First sync the master switch/volume so user changes take effect.
        applyGlobalSoundState()
        val event = TYPE_TO_EVENT[type]
        if (event != null) {
            mSchemeManager.play(mFeedbackController, event)
            return
        }
        // Legacy braille-specific sounds bypass the schemes.
        val legacyResId = LEGACY_RESOURCE_IDS[type]
        if (legacyResId > 0 && mSchemeManager.isEnabled()) {
            mFeedbackController.setVolume(mSchemeManager.getVolume())
            mFeedbackController.playSound(legacyResId)
        }
    }

    /** Directly plays a scheme earcon (usable by other modules). */
    fun playEvent(event: SoundEvent) {
        applyGlobalSoundState()
        mSchemeManager.play(mFeedbackController, event)
    }

    /** 把这条反馈的文案记进历史；没有文案的类型（纯耳标）不记。 */
    private fun recordMessage(type: Int) {
        val resId = TYPE_TO_MESSAGE_RES.getOrNull(type) ?: 0
        if (resId == 0) {
            return
        }
        messageLog.record(mContext.getString(resId))
    }

    /**
     * 成功类结果的播报：读屏公告 + 点显器闪现 + 记入「最近的提示」。
     *
     * 成功时不响任何耳标——对只用耳朵判断的用户，没有失败音就是成功。文案进历史，
     * 是因为「刚才复制成功了吗」这种问题要能回头查。返回至少一条通道是否受理。
     */
    fun announceResult(text: CharSequence): Boolean {
        if (text.isNotEmpty()) {
            messageLog.record(text.toString())
        }
        return announce(text)
    }

    fun formatMessageHistory(limit: Int = FeedbackMessageLog.DEFAULT_LIST_SIZE): String =
            messageLog.format(
                    limit,
                    mContext.getString(R.string.feedback_msg_history_prefix),
                    mContext.getString(R.string.feedback_msg_history_empty))

    /**
     * 把文本交给读屏朗读，同时闪现在点显器上。
     *
     * 以无障碍公告（`TYPE_ANNOUNCEMENT`）投递给读屏：
     * 与 `BrailleImeHostSpeech.sendAnnouncementEvent` 同一条通道：直接投递到
     * `AccessibilityManager`，绕开视图重要度门槛（用 `View.announceForAccessibility`
     * 时，很多 ROM 会把「对无障碍不重要」的公告静默丢掉）。服务里没有视图可用，
     * 只能走这条路。
     *
     * @return true 表示至少一条通道已受理（读屏公告已投递，或点显器已受理闪现）；
     *   不代表读屏一定朗读、点显器一定画得出来
     */
    fun announce(text: CharSequence?): Boolean {
        if (text.isNullOrEmpty()) {
            return false
        }
        val shownOnDisplay = displayAnnouncer?.invoke(text) == true
        return announceForSpeech(text) || shownOnDisplay
    }

    private fun announceForSpeech(text: CharSequence): Boolean {
        return try {
            val manager = mContext.getSystemService(Context.ACCESSIBILITY_SERVICE)
                    as? AccessibilityManager
            if (manager == null || !manager.isEnabled) {
                return false
            }
            val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_ANNOUNCEMENT)
            event.packageName = mContext.packageName
            event.className = FeedbackManager::class.java.name
            event.text.add(text)
            // 事件由系统回收，不要自行 recycle。
            manager.sendAccessibilityEvent(event)
            true
        } catch (t: Throwable) {
            // 公告失败不能影响按键处理链路本身。
            false
        }
    }

    /**
     * Emits feedback if an operation fails (`result` is `false`), and returns
     * `true` always. This is intended to signal that an event was handled even
     * if it fails, but instead emit the appropriate feedback `type`.
     */
    fun emitOnFailure(result: Boolean, type: Int): Boolean {
        if (!result) {
            emitFeedback(type)
        }
        return true
    }

    fun shutdown() {
        mFeedbackController.shutdown()
    }

    companion object {
        const val TYPE_NONE = -1
        const val TYPE_NAVIGATE_OUT_OF_BOUNDS = 0
        const val TYPE_NAVIGATE_INTO_HIERARCHY = 1
        const val TYPE_NAVIGATE_OUT_OF_HIERARCHY = 2
        const val TYPE_DISPLAY_CONNECTED = 3
        const val TYPE_DISPLAY_DISCONNECTED = 4
        const val TYPE_COMMAND_FAILED = 5
        const val TYPE_UNKNOWN_COMMAND = 6
        const val TYPE_GRADE_6_DOT = 7
        const val TYPE_GRADE_8_DOT = 8

        /** Legacy braille-specific sounds that are not part of the sound schemes. */
        private val LEGACY_RESOURCE_IDS = intArrayOf(
            -1, -1, -1,
            R.raw.display_connected,
            R.raw.display_disconnected,
            -1, -1,
            R.raw.grade_6_dot,
            R.raw.grade_8_dot
        )

        /** Scheme events for the feedback types that participate in the schemes. */
        private val TYPE_TO_EVENT = arrayOfNulls<SoundEvent>(9).apply {
            this[TYPE_NAVIGATE_OUT_OF_BOUNDS] = SoundEvent.COMPLETE
            this[TYPE_NAVIGATE_INTO_HIERARCHY] = SoundEvent.CHIME_DOWN
            this[TYPE_NAVIGATE_OUT_OF_HIERARCHY] = SoundEvent.CHIME_UP
            // DISPLAY_CONNECTED / DISPLAY_DISCONNECTED: legacy (null)
            this[TYPE_COMMAND_FAILED] = SoundEvent.COMPLETE
            this[TYPE_UNKNOWN_COMMAND] = SoundEvent.COMPLETE
            // GRADE_6_DOT / GRADE_8_DOT: legacy (null)
        }

        /**
         * 「最近的提示」用哪条文案记历史。
         *
         * 0 表示不记。三类导航越界故意不记：它们是**边界反馈**而不是事件，
         * 读到段落两头时会连成串，记进历史只会把真正重要的连接/失败挤掉。
         */
        private val TYPE_TO_MESSAGE_RES = IntArray(TYPE_TO_EVENT.size).apply {
            this[TYPE_DISPLAY_CONNECTED] = R.string.feedback_msg_connected
            this[TYPE_DISPLAY_DISCONNECTED] = R.string.feedback_msg_disconnected
            this[TYPE_COMMAND_FAILED] = R.string.feedback_msg_command_failed
            this[TYPE_UNKNOWN_COMMAND] = R.string.feedback_msg_unknown_command
            this[TYPE_GRADE_6_DOT] = R.string.feedback_msg_grade_six
            this[TYPE_GRADE_8_DOT] = R.string.feedback_msg_grade_eight
        }
    }
}
