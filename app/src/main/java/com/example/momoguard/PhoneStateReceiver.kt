package com.example.momoguard

import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.util.Log

class PhoneStateReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return

        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE).orEmpty()
        if (state.isBlank()) return
        val previous = lastState
        lastState = state
        Log.d("MoMoGuard", "Phone state broadcast received: $previous -> $state")

        val appContext = context.applicationContext
        val isDefaultDialer =
            appContext.getSystemService(TelecomManager::class.java)?.defaultDialerPackage == appContext.packageName

        when (state) {
            TelephonyManager.EXTRA_STATE_IDLE -> {
                // All calls ended: remove the floating handle, banner, and sidebar immediately.
                GuardOverlayService.endCallOverlay(appContext)
            }
            TelephonyManager.EXTRA_STATE_RINGING -> {
                // First incoming call (or incoming call waiting while already OFFHOOK):
                // ensure the edge handle is visible over the stock Phone app even if CallScreeningService didn't fire.
                if (!isDefaultDialer && GuardOverlayService.canDrawOverlays(appContext)) {
                    GuardOverlayService.showCallHandleIfIdle(appContext)
                }
            }
            TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                if (!isDefaultDialer && GuardOverlayService.canDrawOverlays(appContext)) {
                    if (previous == TelephonyManager.EXTRA_STATE_RINGING && GuardOverlayService.hasWaitingCall) {
                        // A second ringing call (call waiting) was either declined, missed, or accepted
                        // while the first call stays active/held. Clear the top waiting banner cleanly
                        // without tearing down the ongoing call overlay.
                        GuardOverlayService.onWaitingCallResolved(appContext)
                    } else {
                        GuardOverlayService.showCallHandleIfIdle(appContext)
                    }
                }
            }
        }

        if (hasDialerRole(context) || hasCallScreeningRole(context)) return
    }

    private fun hasCallScreeningRole(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val roleManager = context.getSystemService(RoleManager::class.java) ?: return false
        return roleManager.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) &&
            roleManager.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
    }

    private fun hasDialerRole(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val roleManager = context.getSystemService(RoleManager::class.java) ?: return false
        return roleManager.isRoleAvailable(RoleManager.ROLE_DIALER) &&
            roleManager.isRoleHeld(RoleManager.ROLE_DIALER)
    }

    private companion object {
        @Volatile
        var lastState: String = TelephonyManager.EXTRA_STATE_IDLE
    }
}
