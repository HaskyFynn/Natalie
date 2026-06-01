package com.example.momoguard

import java.util.Locale

object MessageRiskResolver {

    fun analyze(analyzer: MomoGuardAnalyzer, text: String): FraudAnalysis {
        return runCatching { analyzer.analyze(text) }.getOrElse {
            fallbackAnalysis(text)
        }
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
}
