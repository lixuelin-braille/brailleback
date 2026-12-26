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

package com.linxi.brailleback

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.googlecode.eyesfree.compat.accessibilityservice.AccessibilityServiceCompatUtils
import com.googlecode.eyesfree.utils.AccessibilityNodeInfoUtils

/**
 * 横向分页阅读器（如微信读书的 ViewPager）翻页辅助。
 *
 * 这类阅读器只向无障碍暴露当前一页；普通 ACTION_SCROLL_FORWARD 对它
 * 不可靠，因此改用等同手指左右划一页的全局手势，并用内容指纹确认换页。
 */

/** 节点可见文字的轻量指纹，用来识别「位置没变但换了一页」的横向翻页。 */
internal fun nodeSignature(node: AccessibilityNodeInfoCompat): Int {
    var hash = 17
    hash = 31 * hash + (node.className?.toString()?.hashCode() ?: 0)
    hash = 31 * hash + (node.text?.toString()?.hashCode() ?: 0)
    hash = 31 * hash + (node.contentDescription?.toString()?.hashCode() ?: 0)
    return hash
}

/** 沿父链找横向翻页容器（微信读书等用 ViewPager 左右翻页）。 */
internal fun DefaultNavigationMode.findHorizontalPager(
        node: AccessibilityNodeInfoCompat): AccessibilityNodeInfoCompat? {
    var current: AccessibilityNodeInfoCompat? = node
    var owned = false
    try {
        var depth = 0
        while (current != null && depth < 24) {
            val className = current.className?.toString() ?: ""
            if (className.contains("ViewPager")) {
                return AccessibilityNodeInfoCompat.obtain(current)
            }
            val parent = current.parent
            if (owned) {
                current.recycle()
            }
            current = parent
            owned = parent != null
            depth++
        }
        return null
    } finally {
        if (owned) {
            current?.recycle()
        }
    }
}

/** 在整棵活动窗口树里找横向翻页容器，兜底当前焦点节点失效/拿不到父链。 */
internal fun DefaultNavigationMode.findHorizontalPagerInTree(
        root: AccessibilityNodeInfoCompat?): AccessibilityNodeInfoCompat? {
    if (root == null) {
        return null
    }
    val queue = ArrayDeque<AccessibilityNodeInfoCompat>()
    queue.add(AccessibilityNodeInfoCompat.obtain(root))
    try {
        var visited = 0
        while (queue.isNotEmpty() && visited < 200) {
            val node = queue.removeFirst()
            visited++
            val className = node.className?.toString() ?: ""
            if (className.contains("ViewPager")) {
                return node
            }
            val childCount = node.childCount
            for (index in 0 until childCount) {
                val child = node.getChild(index)
                if (child != null) {
                    queue.add(child)
                }
            }
            node.recycle()
        }
        return null
    } finally {
        while (queue.isNotEmpty()) {
            queue.removeFirst().recycle()
        }
    }
}

/**
 * 微信读书的页面是横向 ViewPager，无障碍 ACTION_SCROLL_FORWARD 对它的
 * 自定义 RecyclerView 不稳定（返回成功却不一定动，或只动一次）。这里
 * 直接派一个横向滑动手势，等同用户手指划一页；滑完再等页面换好刷新盲文。
 */
internal fun DefaultNavigationMode.dispatchPageTurnGesture(
        container: AccessibilityNodeInfoCompat,
        previous: AccessibilityNodeInfoCompat,
        forward: Boolean): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
        return false
    }
    val bounds = Rect()
    container.getBoundsInScreen(bounds)
    if (bounds.width() <= 0 || bounds.height() <= 0) {
        return false
    }
    val margin = maxOf(1, bounds.width() / 5)
    val y = bounds.centerY().toFloat()
    val startX = (if (forward) bounds.right - margin else bounds.left + margin).toFloat()
    val endX = (if (forward) bounds.left + margin else bounds.right - margin).toFloat()
    val path = Path().apply {
        moveTo(startX, y)
        lineTo(endX, y)
    }
    val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 180L))
            .build()
    val containerCopy = AccessibilityNodeInfoCompat.obtain(container)
    val previousCopy = AccessibilityNodeInfoCompat.obtain(previous)
    val before = collectVisibleNodes(container)
    val beforeBounds = before.map { Rect(it.bounds) }
    val beforeSignatures = before.map { it.signature }
    recycleSnapshots(before)
    val token = ++mScrollSequence
    val callback = object : AccessibilityService.GestureResultCallback() {
        override fun onCompleted(gestureDescription: GestureDescription) {
            if (token == mScrollSequence) {
                scheduleBrailleAfterScroll(containerCopy, previousCopy,
                        forward, beforeBounds, beforeSignatures)
            }
            containerCopy.recycle()
            previousCopy.recycle()
        }

        override fun onCancelled(gestureDescription: GestureDescription) {
            if (token == mScrollSequence) {
                mScrollUpdatePending = false
                mPrevPageEndOnNextScroll = false
            }
            containerCopy.recycle()
            previousCopy.recycle()
        }
    }
    val ok = mAccessibilityService.dispatchGesture(gesture, callback, null)
    if (!ok) {
        containerCopy.recycle()
        previousCopy.recycle()
        return false
    }
    mScrollUpdatePending = true
    mLastScrollBackward = !forward
    onScrollStarted()
    return true
}

/** 在平移溢出、普通滚动也无效时，尝试按横向翻页容器划一页。 */
internal fun DefaultNavigationMode.tryHorizontalPageTurn(
        node: AccessibilityNodeInfoCompat?,
        forward: Boolean): Boolean {
    var pager: AccessibilityNodeInfoCompat? = null
    var previous: AccessibilityNodeInfoCompat? = null
    try {
        val refreshed = node?.let { AccessibilityNodeInfoUtils.refreshNode(it) }
        previous = if (refreshed != null) refreshed else node?.let {
            AccessibilityNodeInfoCompat.obtain(it)
        }
        if (previous != null) {
            pager = findHorizontalPager(previous)
        }
        if (pager == null) {
            val root = AccessibilityServiceCompatUtils.getRootInActiveWindow(
                    mAccessibilityService)
            try {
                pager = findHorizontalPagerInTree(root)
            } finally {
                root?.recycle()
            }
        }
        val targetPager = pager ?: return false
        val targetPrevious = previous ?: targetPager
        return dispatchPageTurnGesture(targetPager, targetPrevious, forward)
    } finally {
        pager?.recycle()
        previous?.recycle()
    }
}
