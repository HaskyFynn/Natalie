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
                // All calls ended: remove floating UI immediately; if the user opted into Proposal 2
                // Decision-Point monitoring and the call was unknown/risky, transition silently to the
                // 5-minute post-call window.
                GuardOverlayService.onAllCallsEnded(appContext)
            }
            TelephonyManager.EXTRA_STATE_RINGING -> {
                // Proposal 1: stay invisible if CallScreeningService already marked this call as a saved contact.
                if (!isDefaultDialer &&
                    GuardOverlayService.canDrawOverlays(appContext) &&
                    !GuardOverlayService.isSilentSavedContactCall
                ) {
                    GuardOverlayService.showCallHandleIfIdle(appContext)
                }
            }
            TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                if (!isDefaultDialer && GuardOverlayService.canDrawOverlays(appContext)) {
                    if (previous == TelephonyManager.EXTRA_STATE_RINGING && GuardOverlayService.hasWaitingCall) {
                        GuardOverlayService.onWaitingCallResolved(appContext)
                    } else if (!GuardOverlayService.isSilentSavedContactCall) {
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
