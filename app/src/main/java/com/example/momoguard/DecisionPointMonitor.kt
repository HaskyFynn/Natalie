package com.example.momoguard

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Opt-in research prototype for Proposal 2 ("Act at the Decision Point").
 *
 * Privacy guardrails:
 *  - Off by default ([GuardPreferences.isDecisionPointEnabled] must be true).
 *  - Requires Android Usage Access (user must grant it explicitly in System Settings).
 *  - Only polls while an unknown/risky call is active OR for up to 5 minutes after it ends.
 *  - Stores ZERO app-usage history — it only checks whether the current foreground package is a
 *    Dialer (likely about to dial *170#) or a Ghanaian MoMo/payment app, triggers once per window,
 *    and stops automatically when the window expires.
 */
class DecisionPointMonitor(
    context: Context,
    private val onDecisionPointReached: (String) -> Unit,
    private val onWindowExpired: () -> Unit
) {
    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())

    private var active = false
    private var triggeredThisWindow = false
    private var expiresAtMs = 0L
    private var inLiveCall = false

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!active) return
            val now = System.currentTimeMillis()
            if (!inLiveCall && now >= expiresAtMs) {
                stop()
                onWindowExpired()
                return
            }

            if (!triggeredThisWindow &&
                GuardPreferences.isDecisionPointEnabled(appContext) &&
                hasUsageStatsAccess(appContext)
            ) {
                val fgPackage = currentForegroundPackage(appContext, now)
                if (fgPackage != null && isHighRiskDecisionApp(fgPackage)) {
                    triggeredThisWindow = true
                    onDecisionPointReached(fgPackage)
                    if (!inLiveCall) {
                        stop()
                        return
                    }
                }
            }

            handler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    /** Starts monitoring while on an unknown/risky call (no expiry until the call ends). */
    fun startForActiveRiskyCall() {
        if (!GuardPreferences.isDecisionPointEnabled(appContext) || !hasUsageStatsAccess(appContext)) {
            return
        }
        inLiveCall = true
        triggeredThisWindow = false
        expiresAtMs = Long.MAX_VALUE
        if (!active) {
            active = true
            handler.removeCallbacks(pollRunnable)
            handler.postDelayed(pollRunnable, POLL_INTERVAL_MS)
        }
    }

    /** Transitions to the 5-minute post-call protection window when a risky call ends. */
    fun startPostCallWindow() {
        if (!GuardPreferences.isDecisionPointEnabled(appContext) || !hasUsageStatsAccess(appContext)) {
            stop()
            onWindowExpired()
            return
        }
        if (triggeredThisWindow) {
            // Already surfaced the one-rule card during this call; no need to keep polling after hang-up.
            stop()
            onWindowExpired()
            return
        }
        inLiveCall = false
        expiresAtMs = System.currentTimeMillis() + POST_CALL_WINDOW_MS
        if (!active) {
            active = true
            handler.removeCallbacks(pollRunnable)
            handler.postDelayed(pollRunnable, POLL_INTERVAL_MS)
        }
    }

    fun isActive(): Boolean = active

    fun stop() {
        active = false
        inLiveCall = false
        handler.removeCallbacks(pollRunnable)
    }

    companion object {
        val POST_CALL_WINDOW_MS: Long = TimeUnit.MINUTES.toMillis(5)
        private const val POLL_INTERVAL_MS = 1_500L
        private const val LOOKBACK_MS = 8_000L

        private val exactHighRiskPackages = setOf(
            // Stock / OEM Dialers (where victims dial *170# / *110#)
            "com.google.android.dialer",
            "com.android.dialer",
            "com.samsung.android.dialer",
            "com.samsung.android.incallui",
            "com.sh.smart.caller",       // Tecno / Infinix / Itel HiOS Dialer
            "com.transsion.dialer",
            // Ghanaian Mobile Money & payment apps
            "com.mtn.momo",
            "com.mtn.momoconsumer",
            "com.my.mtn",
            "com.mtn.gh.mymtn",
            "com.vodafone.cash",
            "com.telecel.play",
            "com.telecel.cash",
            "com.airteltigo.money",
            "com.hubtel.app",
            "com.zeepay.mobile"
        )

        private val highRiskKeywords = listOf(
            "dialer",
            "momo",
            "mymtn",
            "telecel",
            "vodafonecash",
            "airteltigo",
            "atmoney",
            "mobilemoney"
        )

        /** Pure classifier used both at runtime and in unit tests. */
        fun isHighRiskDecisionApp(packageName: String): Boolean {
            val normalized = packageName.trim().lowercase(Locale.US)
            if (normalized.isEmpty()) return false
            if (normalized == "com.example.momoguard") return false
            if (normalized in exactHighRiskPackages) return true
            return highRiskKeywords.any { normalized.contains(it) }
        }

        fun hasUsageStatsAccess(context: Context): Boolean {
            val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            }
            return mode == AppOpsManager.MODE_ALLOWED
        }

        fun usageAccessSettingsIntent(): Intent {
            return Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        private fun currentForegroundPackage(context: Context, nowMs: Long): String? {
            val usm = context.getSystemService(UsageStatsManager::class.java) ?: return null
            val events = runCatching { usm.queryEvents(nowMs - LOOKBACK_MS, nowMs) }.getOrNull() ?: return null
            val event = UsageEvents.Event()
            var latestPackage: String? = null
            var latestTime = 0L
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val isResumed = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) ||
                    @Suppress("DEPRECATION")
                    (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND)
                if (isResumed && event.timeStamp >= latestTime && !event.packageName.isNullOrBlank()) {
                    latestTime = event.timeStamp
                    latestPackage = event.packageName
                }
            }
            return latestPackage
        }
    }
}
