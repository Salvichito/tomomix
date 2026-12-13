package com.fluorescente.tomomix.core

import android.content.Context
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import com.fluorescente.tomomix.TomomixApp

/** TalkBack (the iOS VoiceOver support): whether it's on, and spoken announcements. */
object A11y {
    private val manager get() = TomomixApp.instance.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager

    /** TalkBack (or another screen reader) is exploring by touch. */
    val on: Boolean get() = manager?.let { it.isEnabled && it.isTouchExplorationEnabled } ?: false

    /** Spoken by TalkBack when it's on; hearts are left out. */
    fun announce(text: String) {
        val m = manager ?: return
        if (!on) return
        val clean = text.replace("♥", "").replace("♡", "").trim()
        if (clean.isEmpty()) return
        @Suppress("DEPRECATION")
        val e = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_ANNOUNCEMENT)
        e.packageName = TomomixApp.instance.packageName
        e.className = A11y::class.java.name
        e.text.add(clean)
        runCatching { m.sendAccessibilityEvent(e) }
    }
}
