package com.zamazmi.gs1300home

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/** Remote helper (step 1): once switched on in Accessibility it stays on after restarts. */
class RemoteHelperService : AccessibilityService() {
    override fun onServiceConnected() { instance = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onDestroy() { instance = null; super.onDestroy() }
    companion object { @Volatile var instance: RemoteHelperService? = null }
}
