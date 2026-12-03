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

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class BondedDeviceFilterTest {

  @Test
  fun acceptsLastConnectedDevice() {
    assertTrue(
      DeviceFinder.shouldAutoConnectBondedDevice(ORBIT, ORBIT, emptyList<String>()))
  }

  @Test
  fun acceptsSupportedDevice() {
    assertTrue(DeviceFinder.shouldAutoConnectBondedDevice(ORBIT, null, listOf(ORBIT)))
  }

  @Test
  fun rejectsUnrelatedBondedDevice() {
    assertFalse(DeviceFinder.shouldAutoConnectBondedDevice(TSM, ORBIT, listOf(ORBIT)))
  }

  @Test
  fun rejectsMissingAddress() {
    assertFalse(DeviceFinder.shouldAutoConnectBondedDevice(null, ORBIT, listOf(ORBIT)))
  }

  private companion object {
    private const val ORBIT = "68:09:47:68:54:FE"
    private const val TSM = "00:00:0E:02:D0:0B"
  }
}
