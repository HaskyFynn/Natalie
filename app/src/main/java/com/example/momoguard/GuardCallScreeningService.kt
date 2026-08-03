package com.example.momoguard

import android.telecom.Call
import android.telecom.CallScreeningService
import android.telecom.TelecomManager

class GuardCallScreeningService : CallScreeningService() {

    override fun onScreenCall(callDetails: Call.Details) {
        val rawNumber = callDetails.handle?.schemeSpecificPart.orEmpty()
        var blocked = false

        if (rawNumber.isNotBlank()) {
            val canonicalNumber = PhoneDirectory.findContact(applicationContext, rawNumber)?.address ?: rawNumber
            val timestamp = System.currentTimeMillis()
            val vault = FraudVaultStore.reputation(applicationContext, canonicalNumber)
            blocked = vault?.status == VaultStatus.Blocked
            val knownContact = when (vault?.status) {
                VaultStatus.Trusted -> true
                VaultStatus.Watch, VaultStatus.Blocked -> false
                null -> PhoneDirectory.trustedContact(applicationContext, canonicalNumber)
            }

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
            val pattern = GuardPatternDetector.patternForIncomingCall(
                applicationContext,
                canonicalNumber,
                timestamp
            )
            FraudVaultStore.recordIncomingCall(
                applicationContext,
                canonicalNumber,
                PhoneDirectory.displayName(applicationContext, canonicalNumber),
                timestamp,
                pattern
            )
            pattern?.let {
                val isDefaultDialer = getSystemService(TelecomManager::class.java)?.defaultDialerPackage == packageName
                if (!isDefaultDialer || blocked) {
                    GuardAlertDispatcher.dispatchCallPatternAlert(applicationContext, canonicalNumber, it)
                }
            }
        }

        if (callDetails.callDirection == Call.Details.DIRECTION_INCOMING) {
            respondToCall(
                callDetails,
                CallResponse.Builder()
                    .setDisallowCall(blocked)
                    .setRejectCall(blocked)
                    .setSilenceCall(false)
                    .setSkipCallLog(false)
                    .setSkipNotification(false)
                    .build()
            )
        }
    }
}
