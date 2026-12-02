/*
 * Copyright 2024 Google Inc.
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

package com.googlecode.eyesfree.braille.service.display

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class HidInputReportNormalizerTest {

  @Test
  fun parsesSingleNumberedInputReport() {
    val report = HidInputReportNormalizer.singleInputReport(DESCRIPTOR_REPORT_1_7_BYTES)
    assertNotNull(report)
    assertEquals(1, report!!.id)
    assertEquals(7, report.payloadBytes)
  }

  @Test
  fun returnsNullForMissingDescriptor() {
    assertNull(HidInputReportNormalizer.singleInputReport(null))
    assertNull(HidInputReportNormalizer.singleInputReport(ByteArray(0)))
  }

  @Test
  fun returnsNullForUnnumberedDescriptor() {
    val descriptor =
      bytes(
        0x05, 0x41,
        0xA1, 0x01,
        0x75, 0x08,
        0x95, 0x07,
        0x81, 0x02,
        0xC0,
      )
    assertNull(HidInputReportNormalizer.singleInputReport(descriptor))
  }

  @Test
  fun returnsNullForAmbiguousMultipleInputReports() {
    val descriptor =
      bytes(
        0x05, 0x41,
        0xA1, 0x01,
        0x85, 0x01,
        0x75, 0x08,
        0x95, 0x07,
        0x81, 0x02,
        0x85, 0x02,
        0x75, 0x08,
        0x95, 0x01,
        0x81, 0x02,
        0xC0,
      )
    assertNull(HidInputReportNormalizer.singleInputReport(descriptor))
  }

  @Test
  fun prefixesMissingReportId() {
    val report = HidInputReportNormalizer.singleInputReport(DESCRIPTOR_REPORT_1_7_BYTES)
    val raw = bytes(0x00, 0x00, 0x00, 0x00, 0x00, 0x02, 0x00)
    assertArrayEquals(
      bytes(0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x02, 0x00),
      HidInputReportNormalizer.normalize(raw, report),
    )
  }

  @Test
  fun rewritesZeroPseudoReportId() {
    val report = HidInputReportNormalizer.singleInputReport(DESCRIPTOR_REPORT_1_7_BYTES)
    val raw = bytes(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x04, 0x00)
    assertArrayEquals(
      bytes(0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x04, 0x00),
      HidInputReportNormalizer.normalize(raw, report),
    )
  }

  @Test
  fun leavesWellFormedReportUntouched() {
    val report = HidInputReportNormalizer.singleInputReport(DESCRIPTOR_REPORT_1_7_BYTES)
    val raw = bytes(0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x02, 0x00)
    val result = HidInputReportNormalizer.normalize(raw, report)
    assertSame(raw, result)
    assertArrayEquals(raw, result)
  }

  @Test
  fun leavesUnexpectedLengthUntouched() {
    val report = HidInputReportNormalizer.singleInputReport(DESCRIPTOR_REPORT_1_7_BYTES)
    val raw = bytes(0x01, 0x02, 0x03)
    assertSame(raw, HidInputReportNormalizer.normalize(raw, report))
  }

  @Test
  fun noReportShapeMeansNoChange() {
    val raw = bytes(0x00, 0x00, 0x00, 0x00, 0x00, 0x02, 0x00)
    assertSame(raw, HidInputReportNormalizer.normalize(raw, null))
  }

  @Test
  fun formatsHex() {
    assertEquals("00 7F FF", HidInputReportNormalizer.toHex(bytes(0x00, 0x7F, 0xFF)))
  }

  @Test
  fun parsesFirmwareDescriptorAsSevenByteReportOne() {
    assertEquals(140, FIRMWARE_DESCRIPTOR.size)
    val report = HidInputReportNormalizer.singleInputReport(FIRMWARE_DESCRIPTOR)
    assertNotNull(report)
    assertEquals(1, report!!.id)
    assertEquals(7, report.payloadBytes)
  }

  @Test
  fun restoresReportIdOnFirmwareDescriptor() {
    val report = HidInputReportNormalizer.singleInputReport(FIRMWARE_DESCRIPTOR)
    val raw = bytes(0x00, 0x00, 0x00, 0x00, 0x00, 0x02, 0x00)
    assertArrayEquals(
      bytes(0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x02, 0x00),
      HidInputReportNormalizer.normalize(raw, report),
    )
  }

  private companion object {
    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    /**
     * The 140-byte report descriptor shipped in the Orbit / wujie firmware
     * (app-1.0.5-30.bin at 0x21bd0). Report ID 1 concatenates three Input
     * items: 32 router key bits, 16 key bits, and 8 padding bits.
     */
    private val FIRMWARE_DESCRIPTOR =
      bytes(
        0x05, 0x41, 0x09, 0x01, 0xA1, 0x01,
        0x85, 0x01, 0x05, 0x41, 0x0A, 0xFA,
        0x00, 0x1A, 0x00, 0x01, 0x2A, 0x1F,
        0x01, 0x15, 0x00, 0x25, 0x01, 0x75,
        0x01, 0x95, 0x20, 0x81, 0x02, 0x05,
        0x41, 0x0A, 0x01, 0x02, 0x0A, 0x02,
        0x02, 0x0A, 0x03, 0x02, 0x0A, 0x04,
        0x02, 0x0A, 0x05, 0x02, 0x0A, 0x06,
        0x02, 0x0A, 0x07, 0x02, 0x0A, 0x08,
        0x02, 0x0A, 0x09, 0x02, 0x0A, 0x1A,
        0x02, 0x0A, 0x1B, 0x02, 0x0A, 0x10,
        0x02, 0x0A, 0x11, 0x02, 0x0A, 0x12,
        0x02, 0x0A, 0x13, 0x02, 0x0A, 0x14,
        0x02, 0x15, 0x00, 0x25, 0x01, 0x75,
        0x01, 0x95, 0x10, 0x81, 0x02, 0x75,
        0x01, 0x95, 0x08, 0x81, 0x03, 0x85,
        0x02, 0x05, 0x41, 0x09, 0x01, 0x09,
        0x02, 0xA1, 0x02, 0x09, 0x03, 0x15,
        0x00, 0x26, 0xFF, 0x00, 0x75, 0x08,
        0x95, 0x1E, 0x91, 0x02, 0xC0, 0x85,
        0x03, 0x05, 0x41, 0x09, 0x05, 0x16,
        0x00, 0x00, 0x27, 0xFF, 0xFF, 0x00,
        0x00, 0x75, 0x10, 0x95, 0x01, 0xB1,
        0x02, 0xC0,
      )

    /** Report ID 1, 56 one-bit fields = 7-byte braille payload. */
    private val DESCRIPTOR_REPORT_1_7_BYTES =
      bytes(
        0x05, 0x41,
        0x09, 0x01,
        0xA1, 0x01,
        0x85, 0x01,
        0x05, 0x41,
        0x09, 0x00,
        0x15, 0x00,
        0x25, 0x01,
        0x75, 0x01,
        0x95, 0x38,
        0x81, 0x02,
        0xC0,
      )
  }
}
