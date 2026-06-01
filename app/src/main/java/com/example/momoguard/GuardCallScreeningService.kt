package com.example.momoguard

import android.telecom.Call
import android.telecom.CallScreeningService
import android.telecom.TelecomManager

class GuardCallScreeningService : CallScreeningService() {

    override fun onScreenCall(callDetails: Call.Details) {
        val rawNumber = callDetails.handle?.schemeSpecificPart.orEmpty()
        if (rawNumber.isNotBlank()) {
            val canonicalNumber = PhoneDirectory.findContact(applicationContext, rawNumber)?.address ?: rawNumber
            val timestamp = System.currentTimeMillis()
            GuardStore.saveCallIfFresh(
                applicationContext,
                GuardCall(
                    id = timestamp,
                    timestamp = timestamp,
                    number = canonicalNumber,
                    knownContact = PhoneDirectory.trustedContact(applicationContext, canonicalNumber),
                    type = RecentCallType.Incoming
                )
            )
            GuardPatternDetector.patternForIncomingCall(applicationContext, canonicalNumber, timestamp)?.let { pattern ->
                val isDefaultDialer = getSystemService(TelecomManager::class.java)?.defaultDialerPackage == packageName
                if (!isDefaultDialer) {
                    GuardAlertDispatcher.dispatchCallPatternAlert(applicationContext, canonicalNumber, pattern)
                }
            }
        }

        if (callDetails.callDirection == Call.Details.DIRECTION_INCOMING) {
            respondToCall(
                callDetails,
                CallResponse.Builder()
                    .setDisallowCall(false)
                    .setRejectCall(false)
                    .setSilenceCall(false)
                    .setSkipCallLog(false)
                    .setSkipNotification(false)
                    .build()
            )
        }
    }
}
