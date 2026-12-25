package com.rigware.controller

import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityNodeProvider

/** One thing on the drawn surface a screen reader can land on. step: turn it up (+1) or down (-1). more: extra named actions. */
class Spot(val key: String, val at: RectF, val name: String, val state: String = "", val on: Boolean? = null, val value: Float? = null, val click: (() -> Unit)? = null, val hold: (() -> Unit)? = null, val step: ((Int) -> Unit)? = null, val more: List<Pair<String, () -> Unit>> = emptyList())

/** The surface is one drawing, so without this TalkBack and Switch Access would find nothing on it. */
class Access(private val host: View, private val spots: () -> List<Spot>) : AccessibilityNodeProvider() {
    private var focused = -1; private var hovered = -1
    private val base = 0x7E000100
    override fun createAccessibilityNodeInfo(id: Int): AccessibilityNodeInfo? {
        val all = spots()
        if (id == View.NO_ID) return AccessibilityNodeInfo.obtain(host).also { n -> host.onInitializeAccessibilityNodeInfo(n); all.indices.forEach { n.addChild(host, it) } }
        val s = all.getOrNull(id) ?: return null; val n = AccessibilityNodeInfo.obtain(host, id)
        n.packageName = host.context.packageName; n.setParent(host); n.contentDescription = if (s.state.isEmpty()) s.name else "${s.name}, ${s.state}"
        n.className = if (s.step != null) "android.widget.SeekBar" else if (s.on != null) "android.widget.ToggleButton" else if (s.click != null) "android.widget.Button" else "android.widget.TextView"
        val r = Rect(); s.at.roundOut(r); @Suppress("DEPRECATION") n.setBoundsInParent(r); val w = IntArray(2); host.getLocationOnScreen(w); r.offset(w[0], w[1]); n.setBoundsInScreen(r)
        n.isVisibleToUser = host.isShown; n.isEnabled = true; n.isFocusable = true; n.isAccessibilityFocused = focused == id
        n.addAction(if (focused == id) AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS else AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS)
        if (s.on != null) { n.isCheckable = true; n.isChecked = s.on }
        if (s.click != null) { n.isClickable = true; n.addAction(AccessibilityAction.ACTION_CLICK) }
        if (s.hold != null) { n.isLongClickable = true; n.addAction(AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, "Add motion")) }
        if (s.step != null) { n.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD); n.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD); s.value?.let { n.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT, 0f, 100f, it * 100) } }
        s.more.forEachIndexed { i, (t, _) -> n.addAction(AccessibilityAction(base + i, t)) }
        return n
    }
    override fun performAction(id: Int, action: Int, args: Bundle?): Boolean {
        if (id == View.NO_ID) return host.performAccessibilityAction(action, args)
        val s = spots().getOrNull(id) ?: return false
        when (action) {
            AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> { if (focused == id) return false; focused = id; send(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) }
            AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> { if (focused != id) return false; focused = -1; send(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED) }
            AccessibilityNodeInfo.ACTION_CLICK -> { (s.click ?: return false)(); send(id, AccessibilityEvent.TYPE_VIEW_CLICKED); changed() }
            AccessibilityNodeInfo.ACTION_LONG_CLICK -> (s.hold ?: return false)()
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> { (s.step ?: return false)(if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) 1 else -1); changed() }
            else -> { (s.more.getOrNull(action - base) ?: return false).second(); changed() }
        }
        host.invalidate(); return true
    }
    fun changed() { host.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) }
    /** Finger moving over the screen with TalkBack on. */
    fun hover(x: Float, y: Float, gone: Boolean): Boolean { val id = if (gone) -1 else spots().indexOfLast { it.at.contains(x, y) }; if (id != hovered) { if (hovered >= 0) send(hovered, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT); hovered = id; if (id >= 0) send(id, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER) }; return id >= 0 }
    private fun send(id: Int, type: Int) { val m = host.context.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager; if (!m.isEnabled) return
        @Suppress("DEPRECATION") val e = AccessibilityEvent.obtain(type); e.packageName = host.context.packageName; e.className = "android.widget.Button"; e.setSource(host, id); spots().getOrNull(id)?.let { e.contentDescription = it.name }; host.parent?.requestSendAccessibilityEvent(host, e) }
}
