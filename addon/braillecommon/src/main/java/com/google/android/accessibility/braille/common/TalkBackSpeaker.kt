/*
 * Copyright 2019 Google Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.braille.common

import com.google.android.accessibility.utils.output.FeedbackItem
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions
import com.google.android.accessibility.utils.output.SpeechController.UtteranceCompleteRunnable

/** Exposes TalkBack readout behavior to Braille classes. */
interface TalkBackSpeaker {

  /** Declares the announcement type from Braille keyboard. */
  enum class AnnounceType {
    INTERRUPT,
    INTERRUPT_AND_UNINTERRUPTIBLE_BY_NEW_SPEECH,
    ENQUEUE;

    companion object {
      @JvmStatic
      fun getQueueMode(announceType: AnnounceType): Int =
        when (announceType) {
          ENQUEUE -> SpeechController.QUEUE_MODE_QUEUE
          INTERRUPT -> SpeechController.QUEUE_MODE_INTERRUPT
          INTERRUPT_AND_UNINTERRUPTIBLE_BY_NEW_SPEECH ->
            SpeechController.QUEUE_MODE_INTERRUPT_AND_UNINTERRUPTIBLE_BY_NEW_SPEECH
        }
    }
  }

  fun speak(text: CharSequence, delayMs: Int, speakOptions: SpeakOptions)

  fun speak(text: CharSequence) {
    speak(text, /* delayMs= */ 0, buildSpeakOptions(AnnounceType.ENQUEUE, null))
  }

  fun speak(text: CharSequence, announceType: AnnounceType) {
    speak(text, /* delayMs= */ 0, buildSpeakOptions(announceType, null))
  }

  fun speak(text: CharSequence, delayMs: Int) {
    speak(text, delayMs, buildSpeakOptions(AnnounceType.ENQUEUE, null))
  }

  fun speak(text: CharSequence, delayMs: Int, announceType: AnnounceType) {
    speak(text, delayMs, buildSpeakOptions(announceType, null))
  }

  fun speak(text: CharSequence, utteranceCompleteRunnable: UtteranceCompleteRunnable?) {
    speak(
      text, /* delayMs= */ 0, buildSpeakOptions(AnnounceType.ENQUEUE, utteranceCompleteRunnable),
    )
  }

  fun speak(
    text: CharSequence,
    delayMs: Int,
    utteranceCompleteRunnable: UtteranceCompleteRunnable?,
  ) {
    speak(text, delayMs, buildSpeakOptions(AnnounceType.ENQUEUE, utteranceCompleteRunnable))
  }

  fun speak(
    text: CharSequence,
    announceType: AnnounceType,
    utteranceCompleteRunnable: UtteranceCompleteRunnable?,
  ) {
    speak(text, /* delayMs= */ 0, buildSpeakOptions(announceType, utteranceCompleteRunnable))
  }

  fun speak(
    text: CharSequence,
    delayMs: Int,
    announceType: AnnounceType,
    utteranceCompleteRunnable: UtteranceCompleteRunnable?,
  ) {
    speak(text, delayMs, buildSpeakOptions(announceType, utteranceCompleteRunnable))
  }

  fun buildSpeakOptions(
    announceType: AnnounceType,
    utteranceCompleteRunnable: UtteranceCompleteRunnable?,
  ): SpeakOptions =
    SpeakOptions.create()
      .setQueueMode(AnnounceType.getQueueMode(announceType))
      .setFlags(
        FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_AUDIO_PLAYBACK_ACTIVE or
          FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_MICROPHONE_ACTIVE or
          FeedbackItem.FLAG_FORCE_FEEDBACK_EVEN_IF_SSB_ACTIVE,
      )
      .setCompletedAction(utteranceCompleteRunnable)
}
