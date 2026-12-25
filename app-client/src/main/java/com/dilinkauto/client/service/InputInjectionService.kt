package com.dilinkauto.client.service

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * Accessibility service originally designed for virtual-display input injection.
 *
 * Touch injection itself happens in the VD server process (running as shell UID)
 * over dedicated input port 9639. The AccessibilityService touch injection path
 * is obsolete; this service is retained only for system manifest/setting backwards compatibility.
 */
@Deprecated("Touch injection is handled by VD server shell UID. InputInjectionService is retained only for system manifest backwards compatibility.")
class InputInjectionService : AccessibilityService() {

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}
}
