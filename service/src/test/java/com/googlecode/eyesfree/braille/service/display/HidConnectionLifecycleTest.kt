/*
 * Copyright (C) 2026 The BrailleBack Project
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

package com.googlecode.eyesfree.braille.service.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class HidConnectionLifecycleTest {

  @Test
  fun connectAndDisconnectWaitsForSystemCallback() {
    val lifecycle = HidConnectionLifecycle()

    assertTrue(lifecycle.beginConnect())
    assertTrue(lifecycle.markConnected())
    assertTrue(lifecycle.beginDisconnect())
    assertEquals(HidConnectionLifecycle.State.DISCONNECTING, lifecycle.getState())

    assertTrue(lifecycle.markDisconnected())
    assertEquals(HidConnectionLifecycle.State.IDLE, lifecycle.getState())
    assertFalse(lifecycle.markDisconnected())
  }

  @Test
  fun disconnectDuringConnectCompletesOnlyOnce() {
    val lifecycle = HidConnectionLifecycle()

    assertTrue(lifecycle.beginConnect())
    assertTrue(lifecycle.beginDisconnect())
    assertFalse(lifecycle.beginDisconnect())
    assertTrue(lifecycle.markDisconnected())
    assertFalse(lifecycle.finishDisconnectTimeout())
  }

  @Test
  fun timeoutCompletesTeardownAndLateCallbackIsIgnored() {
    val lifecycle = HidConnectionLifecycle()

    assertTrue(lifecycle.beginConnect())
    assertTrue(lifecycle.markConnected())
    assertTrue(lifecycle.beginDisconnect())
    assertTrue(lifecycle.finishDisconnectTimeout())
    assertEquals(HidConnectionLifecycle.State.IDLE, lifecycle.getState())

    assertFalse(lifecycle.markDisconnected())
  }

  @Test
  fun connectFailureReturnsToIdleAndLateSuccessIsIgnored() {
    val lifecycle = HidConnectionLifecycle()

    assertTrue(lifecycle.beginConnect())
    assertTrue(lifecycle.markConnectFailed())
    assertEquals(HidConnectionLifecycle.State.IDLE, lifecycle.getState())

    assertFalse(lifecycle.markConnected())
    assertFalse(lifecycle.markConnectFailed())
  }

  @Test
  fun connectedCallbackDuringLocalTeardownIsRejected() {
    val lifecycle = HidConnectionLifecycle()

    assertTrue(lifecycle.beginConnect())
    assertTrue(lifecycle.beginDisconnect())
    assertFalse(lifecycle.markConnected())
    assertEquals(HidConnectionLifecycle.State.DISCONNECTING, lifecycle.getState())
  }
}
