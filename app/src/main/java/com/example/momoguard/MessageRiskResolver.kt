package com.example.momoguard

import android.content.Context
import java.util.Locale
import kotlin.math.roundToInt

object MessageRiskResolver {

    fun analyze(analyzer: MomoGuardAnalyzer, text: String): FraudAnalysis {
        return runCatching { analyzer.analyze(text) }.getOrElse {
            fallbackAnalysis(text)
        }
    }

    fun analyzeIncoming(
        analyzer: MomoGuardAnalyzer,
        senderContact: GuardContact?,
        text: String
    ): FraudAnalysis {
        val modelAnalysis = analyze(analyzer, text)
        return calibrateForSender(senderContact, text, modelAnalysis)
    }

    fun analyzeIncoming(
        context: Context,
        analyzer: MomoGuardAnalyzer,
        senderContact: GuardContact?,
        address: String,
        text: String
    ): FraudAnalysis {
        val senderCalibrated = analyzeIncoming(analyzer, senderContact, text)
        return calibrateForVault(senderCalibrated, FraudVaultStore.reputation(context, address))
    }

    internal fun calibrateForVault(
        analysis: FraudAnalysis,
        reputation: VaultReputation?
    ): FraudAnalysis {
        if (reputation == null) return analysis

        val tags = linkedSetOf<String>().apply { addAll(analysis.tags) }
        val score = when (reputation.status) {
            VaultStatus.Blocked -> {
                tags += "Fraud vault: this sender is blocked"
                maxOf(analysis.score, 96)
            }
            VaultStatus.Watch -> {
                tags += "Fraud vault: this sender is on your watch list"
                if (reputation.reportCount >= 2) {
                    tags += "This sender has been reported more than once"
                    maxOf(analysis.score, reputation.score, 75)
                } else {
                    maxOf(analysis.score, reputation.score, 55)
                }
            }
            VaultStatus.Trusted -> {
                if (analysis.score >= 75) {
                    tags += "Trusted sender, but this message still contains strong risk signals"
                    analysis.score
                } else {
                    tags += "Fraud vault: you marked this sender as trusted"
                    minOf(analysis.score, reputation.score, 20)
                }
            }
        }.coerceIn(0, 100)

        val label = when {
            score >= 75 -> RiskLabel.Danger
            score >= 45 -> RiskLabel.Watch
            else -> RiskLabel.Safe
        }
        return analysis.copy(
            fraudProbability = score / 100f,
            safeProbability = 1f - (score / 100f),
            score = score,
            label = label,
            tags = tags.toList(),
            source = if (analysis.source.contains("vault", ignoreCase = true)) {
                analysis.source
            } else {
                analysis.source + " + fraud vault"
            }
        )
    }

    internal fun calibrateForSender(
        senderContact: GuardContact?,
        text: String,
        modelAnalysis: FraudAnalysis
    ): FraudAnalysis {
        val fallback = fallbackAnalysis(text)
        val normalized = text.lowercase(Locale.US)
        val isOfficialSender = senderContact?.type == ContactType.OfficialSender
        val hasLink = Regex("(https?://|www\\.)").containsMatchIn(normalized)
        val asksForSecret = Regex("\\b(pin|otp|password|passcode)\\b").containsMatchIn(normalized)
        val highPressure = Regex("\\b(urgent|immediately|now|blocked|suspended|locked|verify|verification)\\b").containsMatchIn(normalized)
        val asksForAction = Regex("\\b(click|tap|reply|call|dial|transfer|send|share|confirm|update|login)\\b").containsMatchIn(normalized)
        val routineOfficialSignals = routineOfficialSignalCount(normalized)
        val hasSevereSpoofSignal = asksForSecret || (hasLink && highPressure) || (hasLink && asksForAction)
        val looksRoutineOfficial = routineOfficialSignals >= 2 && !hasSevereSpoofSignal

        var score = modelAnalysis.score
        var source = modelAnalysis.source
        val tags = linkedSetOf<String>()
        tags += modelAnalysis.tags

        if (isOfficialSender) {
            source = "Sender-calibrated ensemble"
            tags += "Matched known official sender"

            when {
                looksRoutineOfficial && !hasLink -> {
                    score = minOf(score, 18)
                    tags += "Routine telecom or wallet notice"
                }

                looksRoutineOfficial -> {
                    score = minOf(score, 35)
                    tags += "Official sender lowered the risk score, but the content still deserves a visual check"
                }

                hasSevereSpoofSignal -> {
                    score = maxOf(score, fallback.score, 55)
                    tags += "Official sender IDs can still be spoofed"
                }

                else -> {
                    val blendedScore = ((modelAnalysis.score * 0.45f) + (fallback.score * 0.20f)).roundToInt()
                    score = minOf(score, blendedScore.coerceIn(12, 40))
                    tags += "Official sender context reduced the raw model score"
                }
            }
        } else if (fallback.score >= 45 || hasSevereSpoofSignal) {
            score = maxOf(score, fallback.score)
            if (source != "Fallback rules") {
                source = "Body-text ensemble"
            }
        }

        val clampedScore = score.coerceIn(0, 100)
        val label = when {
            clampedScore >= 75 -> RiskLabel.Danger
            clampedScore >= 45 -> RiskLabel.Watch
            else -> RiskLabel.Safe
        }

        return FraudAnalysis(
            input = text,
            fraudProbability = clampedScore / 100f,
            safeProbability = 1f - (clampedScore / 100f),
            score = clampedScore,
            label = label,
            latencyMs = modelAnalysis.latencyMs,
            tags = tags.toList().ifEmpty { modelAnalysis.tags },
            source = source
        )
    }

    fun fallbackAnalysis(text: String): FraudAnalysis {
        val normalized = text.lowercase(Locale.US)
        var score = 10
        val tags = mutableListOf<String>()

        if (Regex("\\b(pin|otp|password|code)\\b").containsMatchIn(normalized)) {
            score += 35
            tags += "Requests a private security code"
        }
        if (Regex("\\b(urgent|immediately|now|blocked|suspended|locked)\\b").containsMatchIn(normalized)) {
            score += 25
            tags += "Uses urgency or account pressure"
        }
        if (Regex("\\b(prize|bonus|cashback|reward|won)\\b").containsMatchIn(normalized)) {
            score += 20
            tags += "Mentions reward or promotion language"
        }
        if (Regex("(https?://|www\\.)").containsMatchIn(normalized)) {
            score += 20
            tags += "Contains an external link"
        }

        val clampedScore = score.coerceIn(0, 100)
        val label = when {
            clampedScore >= 75 -> RiskLabel.Danger
            clampedScore >= 45 -> RiskLabel.Watch
            else -> RiskLabel.Safe
        }

        return FraudAnalysis(
            input = text,
            fraudProbability = clampedScore / 100f,
            safeProbability = 1f - (clampedScore / 100f),
            score = clampedScore,
            label = label,
            latencyMs = 0L,
            tags = tags.ifEmpty { listOf("Stored with fallback rules; model was unavailable") },
            source = "Fallback rules"
        )
    }

    private fun routineOfficialSignalCount(normalized: String): Int {
        var count = 0

        if (Regex("\\b(transaction|payment|transfer|cash|wallet|momo|telecel|airtel|mtn)\\b").containsMatchIn(normalized)) count++
        if (Regex("\\b(successful|received|sent|credited|debited|processed|completed)\\b").containsMatchIn(normalized)) count++
        if (Regex("\\b(balance|fee|charges|reference|ref|txn)\\b").containsMatchIn(normalized)) count++
        if (Regex("\\b(bundle|airtime|data|voice|package|validity|expires|expiry|recharge|topup|top-up)\\b").containsMatchIn(normalized)) count++
        if (Regex("\\b(thank you|thankyou)\\b").containsMatchIn(normalized)) count++
        if (Regex("\\bghs\\b").containsMatchIn(normalized)) count++

        return count
    }
}
