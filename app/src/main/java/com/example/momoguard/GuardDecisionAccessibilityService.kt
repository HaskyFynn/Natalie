package com.example.momoguard

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Opt-in research prototype Accessibility helper for Proposal 2 ("Act at the Decision Point").
 *
 * Strictly scoped for privacy:
 *  - Off by default; must be explicitly enabled by the user in Android Accessibility Settings.
 *  - Package-filtered in XML ONLY to Phone/Dialer, USSD/STK (`com.android.phone`, `com.android.stk`),
 *    and Ghanaian MoMo apps — never receives events from WhatsApp, banking, browsers, or keyboards.
 *  - Never listens to `typeViewTextChanged` (zero PIN/keystroke reading) and stores ZERO history.
 *  - Immediate no-op outside an active unknown/risky call (or its 5-minute post-call window).
 *  - Detects:
 *      1. Tapping "Keypad" / "Dialpad" inside a live unknown call (`InCallActivity`),
 *      2. USSD / SIM Toolkit cash-out push prompts (`MMIDialogActivity`, `com.android.stk`),
 *      3. Switching to the Dialer keypad or a Ghanaian MoMo app.
 */
class GuardDecisionAccessibilityService : AccessibilityService() {

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        // Fast-path privacy gate: do nothing unless Proposal 2 is enabled AND an unknown/risky call
        // (or its 5-minute post-call window) is currently active.
        if (!GuardPreferences.isDecisionPointEnabled(applicationContext)) return
        if (!GuardOverlayService.isDecisionPointWindowActive) return

        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isEmpty() || pkg == packageName) return

        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                val label = extractSafeClickLabel(event)
                if (DecisionPointMonitor.isInCallKeypadClick(pkg, label)) {
                    Log.d(TAG, "Accessibility detected in-call Keypad tap")
                    GuardOverlayService.notifyDecisionPointReached(
                        applicationContext,
                        DecisionPointMonitor.DecisionStage.InCallKeypad
                    )
                }
            }

            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val cls = event.className?.toString()
                val stage = DecisionPointMonitor.classifyDecisionTarget(pkg, cls)
                if (stage != null) {
                    Log.d(TAG, "Accessibility detected decision stage=$stage")
                    GuardOverlayService.notifyDecisionPointReached(applicationContext, stage)
                }
            }
        }
    }

    override fun onInterrupt() {
        // No continuous state to clean up.
    }

    /**
     * Reads ONLY the clicked button's accessible label (contentDescription/text or immediate non-editable
     * child label in Compose buttons like Google Phone's Keypad button). Never inspects input fields.
     */
    private fun extractSafeClickLabel(event: AccessibilityEvent): String {
        val parts = mutableListOf<String>()
        event.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(parts::add)
        event.text.forEach { cs ->
            cs?.toString()?.takeIf { it.isNotBlank() }?.let(parts::add)
        }
        if (parts.isNotEmpty()) {
            return parts.joinToString(" ")
        }

        val source = event.source ?: return ""
        return try {
            parts += collectButtonLabels(source, depth = 0)
            if (parts.isEmpty()) {
                val parent = source.parent
                if (parent != null) {
                    try {
                        if (!parent.isPassword && !parent.isEditable) {
                            parent.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(parts::add)
                            parent.viewIdResourceName?.substringAfterLast('/')?.takeIf { it.isNotBlank() }?.let(parts::add)
                        }
                    } finally {
                        @Suppress("DEPRECATION")
                        runCatching { parent.recycle() }
                    }
                }
            }
            parts.joinToString(" ")
        } finally {
            @Suppress("DEPRECATION")
            runCatching { source.recycle() }
        }
    }

    private fun collectButtonLabels(node: AccessibilityNodeInfo, depth: Int): List<String> {
        if (depth > 2 || node.isPassword || node.isEditable) return emptyList()
        val labels = mutableListOf<String>()
        node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(labels::add)
        node.text?.toString()?.takeIf { it.isNotBlank() }?.let(labels::add)
        node.viewIdResourceName?.substringAfterLast('/')?.takeIf { it.isNotBlank() }?.let(labels::add)
        if (labels.isNotEmpty()) return labels

        val count = node.childCount.coerceAtMost(6)
        for (index in 0 until count) {
            val child = node.getChild(index) ?: continue
            try {
                labels += collectButtonLabels(child, depth + 1)
                if (labels.isNotEmpty()) break
            } finally {
                @Suppress("DEPRECATION")
                runCatching { child.recycle() }
            }
        }
        return labels
    }

    companion object {
        private const val TAG = "MoMoGuard"

        fun isEnabled(context: Context): Boolean {
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            if (enabledServices.isBlank()) return false
            val expected = ComponentName(context, GuardDecisionAccessibilityService::class.java)
            return enabledServices
                .split(':')
                .mapNotNull { ComponentName.unflattenFromString(it) }
                .any { it == expected }
        }

        fun accessibilitySettingsIntent(): Intent {
            return Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }
}
