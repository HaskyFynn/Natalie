package com.example.momoguard

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.util.Locale

data class CallbackTarget(
    val providerName: String,
    val dialNumber: String,
    val buttonTitleEn: String,
    val buttonTitleTwi: String,
    val subtitleEn: String,
    val subtitleTwi: String,
    val directCallSupported: Boolean = true
)

/**
 * One-Tap Callback helper (Proposal 4).
 *
 * Only runs when the user explicitly taps the button (MoMoGuard never blocks calls automatically):
 *  1. Ends the live call (via DialerCallManager if default dialer, or TelecomManager.endCall()
 *     when ANSWER_PHONE_CALLS is granted on API 28+).
 *  2. Dials the provider's official line (NCA short code 100 on Ghanaian networks) or falls back
 *     to a pre-filled system dialer if endCall() or CALL_PHONE is unavailable on an OEM ROM.
 */
object OneTapCallbackHelper {

    private const val NCA_CALL_CENTRE_CODE = "100"
    private const val HANGUP_TO_DIAL_DELAY_MS = 650L

    fun resolveTarget(
        claim: InCallGuardSidebar.Claim,
        simOperatorName: String? = null
    ): CallbackTarget? {
        val op = simOperatorName.orEmpty().lowercase(Locale.US)
        val simMatchesClaim = when (claim) {
            InCallGuardSidebar.Claim.Mtn -> op.isBlank() || op.contains("mtn")
            InCallGuardSidebar.Claim.Telecel -> op.isBlank() || op.contains("telecel") || op.contains("vodafone")
            InCallGuardSidebar.Claim.At -> op.isBlank() || op.contains("at") || op.contains("airtel") || op.contains("tigo")
            else -> true
        }

        return when (claim) {
            InCallGuardSidebar.Claim.Mtn -> CallbackTarget(
                providerName = "MTN",
                dialNumber = NCA_CALL_CENTRE_CODE,
                buttonTitleEn = "Hang up and call MTN",
                buttonTitleTwi = "Twa frɛ na frɛ MTN",
                subtitleEn = if (simMatchesClaim) {
                    "Ends this call, then dials 100"
                } else {
                    "100 dials your own network; check MTN's official line"
                },
                subtitleTwi = if (simMatchesClaim) {
                    "Twa frɛ yi na bɔ 100"
                } else {
                    "100 frɛ wo ankasa network; hwɛ MTN nɔma paa"
                }
            )

            InCallGuardSidebar.Claim.Telecel -> CallbackTarget(
                providerName = "Telecel",
                dialNumber = NCA_CALL_CENTRE_CODE,
                buttonTitleEn = "Hang up and call Telecel",
                buttonTitleTwi = "Twa frɛ na frɛ Telecel",
                subtitleEn = if (simMatchesClaim) {
                    "Ends this call, then dials 100"
                } else {
                    "100 dials your own network; check Telecel's official line"
                },
                subtitleTwi = if (simMatchesClaim) {
                    "Twa frɛ yi na bɔ 100"
                } else {
                    "100 frɛ wo ankasa network; hwɛ Telecel nɔma paa"
                }
            )

            InCallGuardSidebar.Claim.At -> CallbackTarget(
                providerName = "AT",
                dialNumber = NCA_CALL_CENTRE_CODE,
                buttonTitleEn = "Hang up and call AT",
                buttonTitleTwi = "Twa frɛ na frɛ AT",
                subtitleEn = if (simMatchesClaim) {
                    "Ends this call, then dials 100"
                } else {
                    "100 dials your own network; check AT's official line"
                },
                subtitleTwi = if (simMatchesClaim) {
                    "Twa frɛ yi na bɔ 100"
                } else {
                    "100 frɛ wo ankasa network; hwɛ AT nɔma paa"
                }
            )

            InCallGuardSidebar.Claim.Bank -> CallbackTarget(
                providerName = "your bank",
                dialNumber = "",
                buttonTitleEn = "Hang up and open Dialer",
                buttonTitleTwi = "Twa frɛ na bue Dialer",
                subtitleEn = "Ends this call so you can dial the number on your bank card",
                subtitleTwi = "Twa frɛ yi na frɛ nɔma a ɛwɔ wo bank card so",
                directCallSupported = false
            )

            InCallGuardSidebar.Claim.Relative, InCallGuardSidebar.Claim.Other -> null
        }
    }

    fun detectSimOperatorName(context: Context): String {
        return runCatching {
            val tm = context.getSystemService(TelephonyManager::class.java)
            tm?.simOperatorName.orEmpty().ifBlank { tm?.networkOperatorName.orEmpty() }
        }.getOrDefault("")
    }

    fun hasEndCallPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ANSWER_PHONE_CALLS
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Ends the current call if permitted and then dials [number] (or opens the pre-filled dialer).
     * Returns true if an active call hang-up was executed automatically.
     */
    fun hangUpAndDial(context: Context, number: String = NCA_CALL_CENTRE_CODE): Boolean {
        val appContext = context.applicationContext
        val callOngoing = isInOngoingCall(appContext)
        val ended = if (callOngoing) tryEndActiveCall(appContext) else false

        val delay = if (ended) HANGUP_TO_DIAL_DELAY_MS else 0L
        if (callOngoing && !ended && number.isNotBlank()) {
            Toast.makeText(
                appContext,
                appContext.getString(R.string.callback_fallback_toast, number),
                Toast.LENGTH_LONG
            ).show()
        }

        Handler(Looper.getMainLooper()).postDelayed({
            launchDialOrCall(appContext, number, allowDirectCall = ended || !callOngoing)
        }, delay)

        return ended
    }

    private fun isInOngoingCall(context: Context): Boolean {
        if (DialerCallManager.hasActiveCall()) return true
        val hasPhoneState = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPhoneState) return GuardOverlayService.isCallActive
        return runCatching {
            val tm = context.getSystemService(TelephonyManager::class.java)
            @Suppress("DEPRECATION")
            val state = tm?.callState ?: TelephonyManager.CALL_STATE_IDLE
            state != TelephonyManager.CALL_STATE_IDLE
        }.getOrDefault(GuardOverlayService.isCallActive)
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun tryEndActiveCall(context: Context): Boolean {
        if (DialerCallManager.hasActiveCall()) {
            DialerCallManager.end()
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && hasEndCallPermission(context)) {
            val telecom = context.getSystemService(TelecomManager::class.java)
            if (telecom != null) {
                return runCatching {
                    @Suppress("DEPRECATION")
                    telecom.endCall()
                }.getOrDefault(false)
            }
        }
        return false
    }

    private fun launchDialOrCall(context: Context, number: String, allowDirectCall: Boolean) {
        val trimmed = number.trim()
        if (trimmed.isEmpty()) {
            val dialerIntent = Intent(Intent.ACTION_DIAL).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(dialerIntent) }
            return
        }

        val uri = Uri.parse("tel:${Uri.encode(trimmed)}")
        val hasCallPhone = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

        val action = if (allowDirectCall && hasCallPhone) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val intent = Intent(action, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }.onFailure {
            val fallback = Intent(Intent.ACTION_DIAL, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(fallback) }
        }
    }
}
