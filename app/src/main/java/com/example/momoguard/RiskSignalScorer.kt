package com.example.momoguard

import java.util.Locale
import kotlin.math.roundToInt

data class RiskSignalMatch(
    val id: String,
    val points: Int,
    val tag: String
)

data class RiskSignalAssessment(
    val totalPoints: Int,
    val matches: List<RiskSignalMatch>
) {
    val tags: List<String> get() = matches.map { it.tag }
}

/**
 * Deterministic mobile-money scam signal table.
 *
 * Used alongside TinyBERT ONNX probabilities so high-confidence scam cues (PIN/OTP requests,
 * fake reversals, USSD dial prompts, APK links) directly contribute to the risk score and label,
 * and also powers the offline fallback when the ONNX runtime is unavailable.
 */
object RiskSignalScorer {

    private data class SignalRule(
        val id: String,
        val points: Int,
        val tag: String,
        val pattern: Regex
    )

    private val securityCodePattern = Regex(
        "\\b(pin|otp|password|passcode)\\b|" +
            "\\b(verification|approval|security|secret|reset|momo|sms)\\s+code\\b|" +
            "\\b(share|send|give|enter|confirm|reply|tell)\\b.{0,24}\\bcode\\b"
    )
    private val reversalPattern = Regex(
        "\\b(reversal|reverse\\s+(the\\s+)?(money|cash|transfer|transaction)|" +
            "wrong\\s+(number|transfer)|sent\\s+(you\\s+)?(by\\s+)?mistake|" +
            "send\\s+(it|the\\s+money|cash)?\\s*back|cash\\s+in\\s+received)\\b"
    )
    private val ussdPattern = Regex(
        "(\\*\\d{2,4}[*#0-9]*#)|\\b(dial|press)\\s+(\\*|code|170|110)\\b"
    )
    private val apkLinkPattern = Regex(
        "(https?://|www\\.)\\S+\\.apk\\b|\\b[a-z0-9._-]+\\.apk\\b"
    )
    private val externalLinkPattern = Regex(
        "(https?://|www\\.|\\b(bit\\.ly|tinyurl\\.com|t\\.co|cutt\\.ly|rb\\.gy|wa\\.me)/\\S+)"
    )
    private val urgencyPattern = Regex(
        "\\b(urgent|immediately|right\\s+now|blocked|suspended|locked|deactivated|frozen)\\b|" +
            "\\bwithin\\s+\\d+\\s*(min|mins|minutes|hour|hours)\\b"
    )
    private val rewardPattern = Regex(
        "\\b(prize|bonus|cashback|reward|won|winner|lottery|jackpot|congratulations|free\\s+data|claim\\s+your)\\b"
    )

    private val rules: List<SignalRule> = listOf(
        SignalRule("security_code", 45, "Requests a private security code", securityCodePattern),
        SignalRule("apk_link", 45, "Links to an installable APK file", apkLinkPattern),
        SignalRule("fake_reversal", 35, "Mentions a reversal or send-back request", reversalPattern),
        SignalRule("ussd_prompt", 30, "Asks you to dial a USSD code", ussdPattern),
        SignalRule("urgency", 25, "Uses urgency or account pressure", urgencyPattern),
        SignalRule("external_link", 20, "Contains an external link", externalLinkPattern),
        SignalRule("reward_bait", 20, "Mentions reward or promotion language", rewardPattern)
    )

    fun evaluate(text: String): RiskSignalAssessment {
        val normalized = text.lowercase(Locale.US)
        val matched = mutableListOf<RiskSignalMatch>()
        var hasApk = false

        for (rule in rules) {
            if (rule.id == "external_link" && hasApk) continue
            if (rule.pattern.containsMatchIn(normalized)) {
                if (rule.id == "apk_link") hasApk = true
                matched += RiskSignalMatch(rule.id, rule.points, rule.tag)
            }
        }

        val total = matched.sumOf { it.points }.coerceIn(0, 100)
        return RiskSignalAssessment(totalPoints = total, matches = matched)
    }

    /**
     * Combines TinyBERT fraud probability with deterministic signal points.
     *
     * - If no risk signals fire, the model score is preserved unchanged.
     * - If risk signals fire, they raise (never lower) the final score so obvious scams
     *   such as PIN requests or fake reversals cannot slip under the Watch threshold.
     */
    fun combine(
        input: String,
        modelFraudProbability: Float,
        latencyMs: Long
    ): FraudAnalysis {
        val clampedProb = modelFraudProbability.coerceIn(0f, 1f)
        val modelScore = (clampedProb * 100f).roundToInt().coerceIn(0, 100)
        val assessment = evaluate(input)

        val finalScore = if (assessment.totalPoints == 0) {
            modelScore
        } else {
            val blended = (modelScore + (assessment.totalPoints * 0.65f).roundToInt()).coerceAtMost(100)
            maxOf(modelScore, assessment.totalPoints, blended).coerceIn(0, 100)
        }

        val finalProb = maxOf(clampedProb, finalScore / 100f).coerceIn(0f, 1f)
        val label = labelForScore(finalScore)

        val tags = mutableListOf<String>()
        if (clampedProb >= 0.75f) {
            tags += "AI detected a strong fraud pattern"
        }
        tags += assessment.tags
        if (tags.isEmpty()) {
            tags += when (label) {
                RiskLabel.Safe -> "No major fraud pattern detected"
                RiskLabel.Watch, RiskLabel.Danger -> "AI confidence is mixed; verify independently"
            }
        }

        val source = if (assessment.totalPoints > 0 && finalScore > modelScore) {
            "TinyBERT INT8 + risk signals"
        } else {
            "TinyBERT ONNX INT8"
        }

        return FraudAnalysis(
            input = input,
            fraudProbability = finalProb,
            safeProbability = (1f - finalProb).coerceIn(0f, 1f),
            score = finalScore,
            label = label,
            latencyMs = latencyMs,
            tags = tags,
            source = source
        )
    }

    fun fallbackAnalysis(text: String): FraudAnalysis {
        val assessment = evaluate(text)
        val score = (if (assessment.totalPoints == 0) 10 else assessment.totalPoints).coerceIn(0, 100)
        val label = labelForScore(score)
        val prob = score / 100f
        return FraudAnalysis(
            input = text,
            fraudProbability = prob,
            safeProbability = 1f - prob,
            score = score,
            label = label,
            latencyMs = 0L,
            tags = assessment.tags.ifEmpty { listOf("Checked with risk rules; AI model unavailable") },
            source = "Risk-signal rules"
        )
    }

    fun labelForScore(score: Int): RiskLabel = when {
        score >= 75 -> RiskLabel.Danger
        score >= 45 -> RiskLabel.Watch
        else -> RiskLabel.Safe
    }
}
