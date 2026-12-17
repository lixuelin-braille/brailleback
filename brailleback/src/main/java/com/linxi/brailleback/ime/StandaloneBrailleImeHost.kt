/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 独立键盘宿主：无障碍服务没开时，给移植过来的屏幕盲文键盘（BrailleIme）提供
 * TalkBackForBrailleIme / TalkBackForBrailleCommon 所需的最小能力。
 *
 * 与 BrailleImeHostBridge 的区别：
 *   - 不依赖 BrailleBackService，不碰无障碍节点、全局动作、触摸探索直通区；
 *   - 语音走自带 TTS（BrailleImeHostSpeech，有外部读屏时仍优先发公告）；
 *   - 音效/震动走 FeedbackController(context)；
 *   - 光标移动、删字、空格等输入动作由 EditBuffer 通过 InputConnection 完成，
 *     剪贴板与全选直接对当前 InputConnection 发动作；
 *   - 节点级导航（按标题/链接等）返回 false，键盘据此安静降级。
 */
package com.linxi.brailleback.ime

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import com.google.android.accessibility.braille.interfaces.ScreenReaderActionPerformer.ScreenReaderAction
import com.google.android.accessibility.braille.interfaces.TalkBackForBrailleIme
import com.google.android.accessibility.braille.interfaces.TalkBackForBrailleIme.ServiceStatus
import com.google.android.accessibility.braille.interfaces.TalkBackForBrailleCommon
import com.google.android.accessibility.braille.interfaces.BrailleImeForTalkBack
import com.google.android.accessibility.utils.FocusFinder
import com.google.android.accessibility.utils.output.FeedbackController
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions
import com.linxi.brailleback.BrailleIME

class StandaloneBrailleImeHost(context: Context) :
    TalkBackForBrailleIme, TalkBackForBrailleCommon {

  private val appContext: Context = context.applicationContext
  private val mainHandler = Handler(Looper.getMainLooper())
  private val feedbackController = FeedbackController(appContext)
  private val speech = BrailleImeHostSpeech(appContext)
  private val focusFinder = FocusFinder(null as android.accessibilityservice.AccessibilityService?)
  private var announcementView: View? = null
  private var brailleImeForTalkBack: BrailleImeForTalkBack? = null

  init {
    speech.initTts()
  }

  // ---- TalkBackForBrailleCommon ----

  override fun speak(charSequence: CharSequence?, delayMs: Int, speakOptions: SpeakOptions?) {
    val flush =
        speakOptions != null && speakOptions.mQueueMode == SpeechController.QUEUE_MODE_INTERRUPT
    val announce = {
      val view = announcementView
      val viaAnnouncement = speech.hasExternalScreenReader() && view != null
      if (viaAnnouncement && speech.sendAnnouncementEvent(charSequence)) {
        // 已交给读屏朗读，不再重复出声。
      } else {
        speech.speakNow(charSequence, flush)
      }
      if (speakOptions != null && speakOptions.mCompletedAction != null) {
        speakOptions.mCompletedAction?.run(/* status= */ 0)
      }
    }
    if (delayMs > 0) {
      mainHandler.postDelayed(announce, delayMs.toLong())
    } else {
      announce()
    }
  }

  override fun setAnnouncementView(view: View?) {
    announcementView = view
  }

  override fun getFeedBackController(): FeedbackController {
    return feedbackController
  }

  // ---- TalkBackForBrailleIme ----

  override fun performAction(action: ScreenReaderAction, vararg arg: Any?): Boolean {
    if (action == ScreenReaderAction.STOP_READING) {
      interruptSpeak()
      return true
    }
    val ic = BrailleIME.getActiveInstance()?.currentInputConnection ?: return false
    return when (action) {
      ScreenReaderAction.CUT -> ic.performContextMenuAction(android.R.id.cut)
      ScreenReaderAction.COPY -> ic.performContextMenuAction(android.R.id.copy)
      ScreenReaderAction.PASTE -> ic.performContextMenuAction(android.R.id.paste)
      ScreenReaderAction.SELECT_ALL -> ic.performContextMenuAction(android.R.id.selectAll)
      ScreenReaderAction.CURSOR_TO_BEGINNING -> ic.setSelection(0, 0)
      ScreenReaderAction.CURSOR_TO_END -> {
        val end = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)?.text?.length
        if (end != null) ic.setSelection(end, end) else false
      }
      else -> false
    }
  }

  override fun onBrailleImeActivated(
      disableEbt: Boolean,
      usePassThrough: Boolean,
      passThroughRegion: android.graphics.Region?,
  ) {
    // 没有无障碍服务，不存在触摸探索抢占；无需处理直通区。
  }

  override fun onBrailleImeInactivated(usePassThrough: Boolean) {
    // 同上。
  }

  override fun setInputMethodEnabled(): Boolean {
    // 普通应用无权写 ENABLED_INPUT_METHODS，设置页会引导用户去系统设置。
    return false
  }

  override fun getWindowManager(): WindowManager {
    return appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
  }

  override fun getServiceStatus(): ServiceStatus {
    return ServiceStatus.ON
  }

  override fun interruptSpeak() {
    speech.interrupt()
  }

  override fun disableSilenceOnProximity() {
    // 无读屏，贴近静音无需处理。
  }

  override fun restoreSilenceOnProximity() {
    // 同上。
  }

  override fun isContextMenuExist(): Boolean {
    return false
  }

  override fun isVibrationFeedbackEnabled(): Boolean {
    return true
  }

  override fun shouldAnnounceCharacterForOnScreenKeyboard(): Boolean {
    return true
  }

  override fun shouldAnnounceCharacterForPhysicalKeyboard(): Boolean {
    return true
  }

  override fun shouldUseCharacterGranularity(): Boolean {
    return true
  }

  override fun isCurrentGranularityTypoCorrection(): Boolean {
    return false
  }

  override fun isHideScreenMode(): Boolean {
    return false
  }

  override fun resetGranularity() {
    // 独立模式固定字符粒度，无需重置。
  }

  override fun getBrailleImeForTalkBackProvider(): TalkBackForBrailleIme.BrailleImeForTalkBackProvider {
    return TalkBackForBrailleIme.BrailleImeForTalkBackProvider { brailleImeForTalkBack }
  }

  override fun setBrailleImeForTalkBack(brailleImeForTalkBack: BrailleImeForTalkBack?) {
    this.brailleImeForTalkBack = brailleImeForTalkBack
  }

  override fun createFocusFinder(): FocusFinder {
    return focusFinder
  }
}
