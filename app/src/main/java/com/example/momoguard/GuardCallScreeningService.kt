package com.example.momoguard

import android.telecom.Call
import android.telecom.CallScreeningService
import android.telecom.TelecomManager

class GuardCallScreeningService : CallScreeningService() {

    override fun onScreenCall(callDetails: Call.Details) {
        val rawNumber = callDetails.handle?.schemeSpecificPart.orEmpty()
        if (rawNumber.isNotBlank()) {
            val canonicalNumber = PhoneDirectory.findContact(applicationContext, rawNumber)?.address ?: rawNumber
            val knownContact = PhoneDirectory.trustedContact(applicationContext, canonicalNumber)
            val timestamp = System.currentTimeMillis()

            GuardStore.saveCallIfFresh(
                applicationContext,
                GuardCall(
                    id = timestamp,
                    timestamp = timestamp,
                    number = canonicalNumber,
                    knownContact = knownContact,
                    type = RecentCallType.Incoming
                )
            )

            val isDefaultDialer = getSystemService(TelecomManager::class.java)?.defaultDialerPackage == packageName
            val pattern = GuardPatternDetector.patternForIncomingCall(applicationContext, canonicalNumber, timestamp)

            if (!isDefaultDialer) {
                when {
                    pattern != null -> {
                        GuardAlertDispatcher.dispatchCallPatternAlert(applicationContext, canonicalNumber, pattern)
                    }
                    GuardOverlayService.canDrawOverlays(applicationContext) -> {
                        // Unknown callers show both the top alert banner and edge handle;
                        // saved contacts show only the quiet green edge handle during the call.
                        GuardOverlayService.showCallAlert(
                            context = applicationContext,
                            number = canonicalNumber,
                            displayName = PhoneDirectory.displayName(applicationContext, canonicalNumber),
                            knownContact = knownContact,
                            label = if (knownContact) RiskLabel.Safe else RiskLabel.Watch,
                            score = if (knownContact) 10 else 52,
                            title = if (knownContact) "Saved contact" else "Unknown caller",
                            detail = if (knownContact) {
                                "Saved in your contacts. Stay cautious only if they ask for a PIN or urgent transfer."
                            } else {
                                "Not in your contacts. Tap Open Guard if they ask for a PIN, code, or reversal."
                            },
                            showBanner = !knownContact
                        )
                    }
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
