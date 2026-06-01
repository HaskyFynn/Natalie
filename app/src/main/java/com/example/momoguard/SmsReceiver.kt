package com.example.momoguard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
class SmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION &&
            intent.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION
        ) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent).toList()
        if (messages.isEmpty()) return

        val sender = messages.firstOrNull()?.originatingAddress ?: "Unknown"
        val body = messages.joinToString(separator = "") { it.messageBody.orEmpty() }.trim()
        if (body.isBlank()) return

        val pendingResult = goAsync()
        Thread {
            val analyzer = MomoGuardAnalyzer(context.applicationContext)
            try {
                val analysis = MessageRiskResolver.analyze(analyzer, body)
                val normalizedAddress = PhoneDirectory.findContact(context.applicationContext, sender)?.address ?: sender
                val timestamp = System.currentTimeMillis()
                val pattern = GuardPatternDetector.patternForIncomingMessage(
                    context.applicationContext,
                    normalizedAddress,
                    timestamp,
                    analysis
                )
                val storedMessage = GuardMessage(
                    id = timestamp,
                    timestamp = timestamp,
                    sender = PhoneDirectory.displayName(context.applicationContext, normalizedAddress),
                    address = normalizedAddress,
                    body = body,
                    direction = MessageDirection.Incoming,
                    label = analysis.label,
                    score = analysis.score,
                    tags = analysis.tags + listOfNotNull(pattern?.detail),
                    simulated = false
                )

                GuardStore.saveIncomingMessage(context.applicationContext, storedMessage)
                GuardAlertDispatcher.dispatchIncomingMessageAlert(
                    context.applicationContext,
                    storedMessage,
                    analysis,
                    pattern
                )
            } finally {
                analyzer.close()
                pendingResult.finish()
            }
        }.start()
    }
}
