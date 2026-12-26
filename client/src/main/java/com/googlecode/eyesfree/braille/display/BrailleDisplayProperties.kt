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

package com.googlecode.eyesfree.braille.display

import android.os.Parcel
import android.os.Parcelable
import java.util.Collections

/**
 * Properties of a braille display such as dimensions and keyboard
 * configuration.
 */
class BrailleDisplayProperties(
    val numTextCells: Int,
    val numStatusCells: Int,
    val keyBindings: Array<BrailleKeyBinding>,
    val friendlyKeyNames: Map<String, String>,
    /** 仅 Metec 40+2 三键机型（42 格、bd1_3s）为 true，用于放行 42 格正文与导出。 */
    val isMetec40Plus2ThreeKey: Boolean = false
) : Parcelable {

    override fun toString(): String = String.format(
        "BrailleDisplayProperties [numTextCells: %d, numStatusCells: %d, " +
            "keyBindings: %d, isMetec40Plus2ThreeKey: %b]",
        numTextCells, numStatusCells, keyBindings.size, isMetec40Plus2ThreeKey
    )

    override fun describeContents(): Int = 0

    override fun writeToParcel(out: Parcel, flags: Int) {
        out.writeInt(numTextCells)
        out.writeInt(numStatusCells)
        out.writeTypedArray(keyBindings, flags)
        out.writeInt(friendlyKeyNames.size)
        for ((key, value) in friendlyKeyNames) {
            out.writeString(key)
            out.writeString(value)
        }
        out.writeInt(if (isMetec40Plus2ThreeKey) 1 else 0)
    }

    private constructor(`in`: Parcel) : this(
        numTextCells = `in`.readInt(),
        numStatusCells = `in`.readInt(),
        // 老版本写入时可能没有按键绑定，读回为空时用空数组而不是崩在构造里。
        keyBindings = `in`.createTypedArray(BrailleKeyBinding.CREATOR) ?: emptyArray(),
        friendlyKeyNames = readFriendlyKeyNames(`in`),
        isMetec40Plus2ThreeKey = `in`.readInt() != 0
    )

    companion object {
        private fun readFriendlyKeyNames(`in`: Parcel): Map<String, String> {
            val size = `in`.readInt()
            val names = HashMap<String, String>(size)
            for (i in 0 until size) {
                // 反序列化必须读写成对：即使键为空也要把后面的值读完，否则字段会错位。
                val key = `in`.readString()
                val value = `in`.readString()
                if (key != null) {
                    names[key] = value ?: ""
                }
            }
            return Collections.unmodifiableMap(names)
        }

        @JvmField
        val CREATOR: Parcelable.Creator<BrailleDisplayProperties> =
            object : Parcelable.Creator<BrailleDisplayProperties> {
                override fun createFromParcel(`in`: Parcel): BrailleDisplayProperties =
                    BrailleDisplayProperties(`in`)

                override fun newArray(size: Int): Array<BrailleDisplayProperties?> =
                    arrayOfNulls(size)
            }
    }
}
