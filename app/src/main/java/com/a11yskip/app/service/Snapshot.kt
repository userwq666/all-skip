package com.a11yskip.app.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.a11yskip.app.core.Rect01
import com.a11yskip.app.core.UiNode

/**
 * Converts the live accessibility tree into plain data.
 *
 * Everything past this file works on [UiNode], which is why the matching logic can be
 * unit-tested without a device. The conversion is also where pixels become normalized
 * coordinates: rules must not depend on one device's resolution.
 */
object Snapshot {

    private const val MAX_NODES = 1200
    private const val MAX_DEPTH = 40

    fun flatten(root: AccessibilityNodeInfo?, screenWidth: Int, screenHeight: Int): List<UiNode> {
        if (root == null || screenWidth <= 0 || screenHeight <= 0) return emptyList()
        val out = ArrayList<UiNode>(64)
        val w = screenWidth.toFloat()
        val h = screenHeight.toFloat()
        val rect = Rect()

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > MAX_DEPTH || out.size >= MAX_NODES) return
            if (!node.isVisibleToUser) return

            node.getBoundsInScreen(rect)
            if (rect.width() > 0 && rect.height() > 0) {
                out += UiNode(
                    text = node.text?.toString().orEmpty(),
                    desc = node.contentDescription?.toString().orEmpty(),
                    viewId = node.viewIdResourceName.orEmpty(),
                    className = node.className?.toString().orEmpty(),
                    bounds = Rect01(
                        rect.left / w,
                        rect.top / h,
                        rect.right / w,
                        rect.bottom / h,
                    ),
                    clickable = node.isClickable,
                    leaf = node.childCount == 0,
                    depth = depth,
                )
            }

            for (index in 0 until node.childCount) {
                walk(node.getChild(index), depth + 1)
                if (out.size >= MAX_NODES) return
            }
        }

        walk(root, 0)
        return out
    }

    /** Screen size in pixels; the coordinate space every Rect01 is relative to. */
    fun screenSize(service: AccessibilityService): Pair<Int, Int> {
        val metrics = service.resources.displayMetrics
        return metrics.widthPixels to metrics.heightPixels
    }
}
