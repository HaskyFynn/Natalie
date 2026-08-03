package com.example.momoguard

import java.util.concurrent.TimeUnit

data class CrossChannelPattern(
    val title: String,
    val detail: String,
    val severity: RiskLabel,
    val spamScore: Int,
    val matchedNumber: String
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
        val vault = FraudVaultStore.reputation(context, address)
        if (vault?.status == VaultStatus.Trusted) return null
        if (vault == null && PhoneDirectory.trustedContact(context, address)) return null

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
        val title = if (analysis.score >= 75) {
            "Likely scam sequence"
        } else {
            "Call and message pattern noticed"
        }
        val detail = buildString {
            append("This number called ")
            append(minutesAgo)
            append(" min ago and has now sent a message scored ")
            append(analysis.score)
            append("% likely spam.")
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
            matchedNumber = address
        )
    }

    fun patternForIncomingCall(
        context: android.content.Context,
        address: String,
        timestamp: Long
    ): CrossChannelPattern? {
        val vault = FraudVaultStore.reputation(context, address)
        when (vault?.status) {
            VaultStatus.Blocked -> {
                return CrossChannelPattern(
                    title = "Blocked caller",
                    detail = vault.latestReason.ifBlank {
                        "This number is blocked in your fraud vault and will be rejected while live screening is enabled."
                    },
                    severity = RiskLabel.Danger,
                    spamScore = 100,
                    matchedNumber = address
                )
            }
            VaultStatus.Watch -> {
                val score = vault.score.coerceAtLeast(55)
                return CrossChannelPattern(
                    title = if (score >= 75) "High-risk caller" else "Number on your watch list",
                    detail = vault.latestReason.ifBlank {
                        "This number has prior risk evidence in your fraud vault. Verify the caller before acting."
                    },
                    severity = if (score >= 75) RiskLabel.Danger else RiskLabel.Watch,
                    spamScore = score,
                    matchedNumber = address
                )
            }
            VaultStatus.Trusted -> return null
            null -> Unit
        }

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
        val title = if (severity == RiskLabel.Danger) {
            "Likely scam call"
        } else {
            "Possible follow-up scam call"
        }
        val detail = "This unsaved number sent a message scored $spamScore% likely spam $minutesAgo min ago and is now calling."
        return CrossChannelPattern(
            title = title,
            detail = detail,
            severity = severity,
            spamScore = spamScore,
            matchedNumber = address
        )
    }

    private fun elapsedMinutes(deltaMs: Long): Long {
        return maxOf(1L, TimeUnit.MILLISECONDS.toMinutes(deltaMs).coerceAtLeast(1L))
    }
}
