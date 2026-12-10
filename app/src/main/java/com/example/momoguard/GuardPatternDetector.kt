package com.example.momoguard

import java.util.concurrent.TimeUnit

data class CrossChannelPattern(
    val title: String,
    val detail: String,
    val severity: RiskLabel,
    val spamScore: Int,
    val matchedNumber: String,
    val scamType: ScamType = ScamType.GeneralScam
)

object GuardPatternDetector {
    private val windowMs = TimeUnit.MINUTES.toMillis(5)

    fun patternForIncomingMessage(
        context: android.content.Context,
        address: String,
        timestamp: Long,
        analysis: FraudAnalysis
    ): CrossChannelPattern? {
        if (analysis.label == RiskLabel.Safe) return null
        if (PhoneDirectory.trustedContact(context, address)) return null

        val recentCalls = CallHistoryRepository.loadRecentCalls(context, 40).filter { call ->
            PhoneDirectory.normalizeAddress(call.number) == PhoneDirectory.normalizeAddress(address) &&
                !call.knownContact &&
                call.timestamp <= timestamp &&
                timestamp - call.timestamp <= windowMs &&
                call.type != RecentCallType.Outgoing
        }
        if (recentCalls.isEmpty()) return null

        val latest = recentCalls.maxByOrNull { it.timestamp } ?: return null
        val minutesAgo = elapsedMinutes(timestamp - latest.timestamp)
        val callCount = recentCalls.size
        val scamType = if (analysis.scamType != ScamType.None) {
            analysis.scamType
        } else {
            RiskSignalScorer.classifyScamType(analysis.input, analysis.label)
        }
        val title = scamType.label(twi = false).ifBlank {
            if (analysis.score >= 75) "Likely scam sequence" else "Call and message pattern noticed"
        }
        val detail = buildString {
            append("This unsaved number called ")
            append(minutesAgo)
            append(" min ago and just sent a ")
            append(scamType.label(twi = false).ifBlank { "suspicious" }.lowercase())
            append(" message.")
            if (callCount > 1) {
                append(" It has tried ")
                append(callCount)
                append(" times in the last 5 minutes.")
            }
        }
        val severity = if (analysis.score >= 75 || callCount > 1) RiskLabel.Danger else RiskLabel.Watch
        return CrossChannelPattern(
            title = title,
            detail = detail,
            severity = severity,
            spamScore = analysis.score,
            matchedNumber = address,
            scamType = scamType
        )
    }

    fun patternForIncomingCall(
        context: android.content.Context,
        address: String,
        timestamp: Long
    ): CrossChannelPattern? {
        if (PhoneDirectory.trustedContact(context, address)) return null

        val matchingMessages = GuardStore.loadAllMessages(context).filter { message ->
            PhoneDirectory.normalizeAddress(message.address) == PhoneDirectory.normalizeAddress(address) &&
                message.direction == MessageDirection.Incoming &&
                (message.label == RiskLabel.Watch || message.label == RiskLabel.Danger) &&
                message.timestamp <= timestamp &&
                timestamp - message.timestamp <= windowMs
        }
        if (matchingMessages.isEmpty()) return null

        val riskiest = matchingMessages.maxWithOrNull(
            compareBy<GuardMessage> { it.score ?: 0 }.thenBy { it.timestamp }
        ) ?: return null
        val minutesAgo = elapsedMinutes(timestamp - riskiest.timestamp)
        val spamScore = riskiest.score ?: 0
        val severity = if (spamScore >= 75) RiskLabel.Danger else RiskLabel.Watch
        val scamType = RiskSignalScorer.classifyScamType(riskiest.body, severity)
        val title = scamType.headline(twi = false).ifBlank {
            if (severity == RiskLabel.Danger) "Likely scam call" else "Possible follow-up scam call"
        }
        val typeName = scamType.label(twi = false).ifBlank { "suspicious" }
        val detail = "$typeName SMS from this unsaved number $minutesAgo min ago — now calling."
        return CrossChannelPattern(
            title = title,
            detail = detail,
            severity = severity,
            spamScore = spamScore,
            matchedNumber = address,
            scamType = scamType
        )
    }

    private fun elapsedMinutes(deltaMs: Long): Long {
        return maxOf(1L, TimeUnit.MILLISECONDS.toMinutes(deltaMs).coerceAtLeast(1L))
    }
}
