package com.example.momoguard

import java.util.Locale
import kotlin.math.roundToInt

data class RiskSignalMatch(
    val id: String,
    val points: Int,
    val tag: String,
    val scamType: ScamType
)

data class RiskSignalAssessment(
    val totalPoints: Int,
    val matches: List<RiskSignalMatch>,
    val primaryScamType: ScamType,
    val normalizedText: String
) {
    val tags: List<String> get() = matches.map { it.tag }
}

/**
 * Deterministic Ghanaian mobile-money scam signal table & local scam-type classifier
 * (Audit Fix #1 + Proposal 3: Name the Local Scam Type).
 *
 * Cleans GHS/GHC amounts, phone numbers, and *170# USSD strings via [ScamTextNormalizer] first,
 * checks local Ghanaian scam phrases ("send give me", "cashout approval", "wrongly credited",
 * "Maame", "Sister", "Sika", SIM-block threats), and outputs a named [ScamType] alongside the
 * combined TinyBERT score.
 */
object RiskSignalScorer {

    private data class SignalRule(
        val id: String,
        val points: Int,
        val tag: String,
        val scamType: ScamType,
        val pattern: Regex
    )

    private val securityCodePattern = Regex(
        "\\b(pin|otp|password|passcode)\\b|" +
            "\\b(verification|approval|security|secret|reset|momo|sms)\\s+code\\b|" +
            "\\b(cash[\\s-]?out\\s+approval|approve\\s+(the\\s+)?cash[\\s-]?out|allow\\s+cash[\\s-]?out)\\b|" +
            "\\b(share|send|give|enter|confirm|reply|tell)\\b.{0,24}\\bcode\\b"
    )
    private val reversalPattern = Regex(
        "\\b(reversal|reverse\\s+(the\\s+)?(money|cash|transfer|transaction)|" +
            "wrong\\s+(number|transfer)|wrongly\\s+(credited|sent|deposited)|" +
            "sent\\s+(you\\s+)?(by\\s+)?mistake|" +
            "send\\s+(it|the\\s+money|cash)?\\s*back|" +
            "send\\s+give\\s+me|cash\\s+in\\s+received)\\b"
    )
    private val simBlockPattern = Regex(
        "\\b(sim|line|wallet|momo\\s+account|account)\\b.{0,28}\\b(block(ed)?|suspend(ed)?|deactivat(ed|e)|lock(ed)?|terminat(ed|e)|disconnect(ed)?)\\b|" +
            "\\b(block(ed)?|suspend(ed)?|deactivat(ed|e))\\b.{0,20}\\b(sim|momo|wallet|line)\\b"
    )
    private val telcoImpersonationPattern = Regex(
        "\\b(mtn|telecel|vodafone|airteltigo|at\\s+money|mobile\\s+money|momo)\\s+(agent|staff|office|customer\\s+care|support|official|head\\s+office)\\b"
    )
    private val familyEmergencyPattern = Regex(
        "\\b(maame|mama|sister|bro|brother|auntie|uncle|family|relative)\\b.{0,40}\\b(sika|money|cash|send|momo|hospital|accident|emergency|urgent|help|arrested|police)\\b|" +
            "\\b(sika|hospital|accident|emergency)\\b.{0,40}\\b(maame|mama|sister|bro|brother|send\\s+give\\s+me|send\\s+me)\\b"
    )
    private val ussdPattern = Regex(
        "\\[ussd]|(\\*\\d{2,4}[*#0-9]*#)|\\b(dial|press)\\s+(\\*|code|170|110)\\b"
    )
    private val apkLinkPattern = Regex(
        "(https?://|www\\.)\\S+\\.apk\\b|\\b[a-z0-9._-]+\\.apk\\b"
    )
    private val externalLinkPattern = Regex(
        "(https?://|www\\.|\\b(bit\\.ly|tinyurl\\.com|t\\.co|cutt\\.ly|rb\\.gy|wa\\.me)/\\S+)"
    )
    private val urgencyPattern = Regex(
        "\\b(urgent(ly)?|immediately|right\\s+now|blocked|suspended|locked|deactivated|frozen)\\b|" +
            "\\bwithin\\s+\\d+\\s*(min|mins|minutes|hour|hours)\\b"
    )
    private val rewardPattern = Regex(
        "\\b(prize|bonus|cashback|reward|won|winner|lottery|jackpot|congratulations|free\\s+data|claim\\s+your|promo\\s+winner)\\b"
    )

    private val rules: List<SignalRule> = listOf(
        SignalRule("security_code", 45, "Requests a PIN, OTP, security code, or cash-out approval", ScamType.PinOrOtpRequest, securityCodePattern),
        SignalRule("apk_link", 45, "Links to an installable APK file", ScamType.GeneralScam, apkLinkPattern),
        SignalRule("fake_reversal", 45, "Mentions a fake reversal, wrong credit, or send-back request", ScamType.FakeReversal, reversalPattern),
        SignalRule("sim_block", 45, "Threatens a SIM or MoMo account block", ScamType.SimBlockThreat, simBlockPattern),
        SignalRule("family_emergency", 45, "Urgent money plea claiming to be family (Maame/Sister/Sika)", ScamType.FamilyEmergency, familyEmergencyPattern),
        SignalRule("telco_impersonation", 35, "Claims to be MTN, Telecel, or MoMo staff", ScamType.FakeTelcoClaim, telcoImpersonationPattern),
        SignalRule("ussd_prompt", 30, "Asks you to dial a USSD code (*170#)", ScamType.FakeReversal, ussdPattern),
        SignalRule("reward_bait", 45, "Fake prize or promotion claim", ScamType.FakePrize, rewardPattern),
        SignalRule("urgency", 25, "Uses urgency or account pressure", ScamType.GeneralScam, urgencyPattern),
        SignalRule("external_link", 20, "Contains an external link", ScamType.GeneralScam, externalLinkPattern)
    )

    fun evaluate(text: String): RiskSignalAssessment {
        val cleaned = ScamTextNormalizer.normalize(text)
        val normalized = cleaned.lowercase(Locale.US)
        val matched = mutableListOf<RiskSignalMatch>()
        var hasApk = false

        for (rule in rules) {
            if (rule.id == "external_link" && hasApk) continue
            if (rule.pattern.containsMatchIn(normalized)) {
                if (rule.id == "apk_link") hasApk = true
                matched += RiskSignalMatch(rule.id, rule.points, rule.tag, rule.scamType)
            }
        }

        val total = matched.sumOf { it.points }.coerceIn(0, 100)
        val scamType = pickPrimaryScamType(matched)
        return RiskSignalAssessment(
            totalPoints = total,
            matches = matched,
            primaryScamType = scamType,
            normalizedText = cleaned
        )
    }

    /** Classifies the most specific local [ScamType] from raw text (e.g. an SMS matched to a call). */
    fun classifyScamType(text: String, fallbackLabel: RiskLabel = RiskLabel.Watch): ScamType {
        val assessment = evaluate(text)
        if (assessment.primaryScamType != ScamType.None) return assessment.primaryScamType
        return if (fallbackLabel == RiskLabel.Safe) ScamType.None else ScamType.GeneralScam
    }

    private fun pickPrimaryScamType(matches: List<RiskSignalMatch>): ScamType {
        if (matches.isEmpty()) return ScamType.None
        // Priority order for user-facing threat labels (most actionable local scam type first):
        val priority = listOf(
            ScamType.PinOrOtpRequest,
            ScamType.FakeReversal,
            ScamType.SimBlockThreat,
            ScamType.FakeTelcoClaim,
            ScamType.FamilyEmergency,
            ScamType.FakePrize,
            ScamType.GeneralScam
        )
        for (candidate in priority) {
            if (matches.any { it.scamType == candidate }) return candidate
        }
        return ScamType.GeneralScam
    }

    /**
     * Combines TinyBERT fraud probability with deterministic signal points.
     *
     * - If no risk signals fire, the model score is preserved unchanged.
     * - If risk signals fire, they raise (never lower) the final score so obvious scams
     *   such as PIN requests, cash-out approvals, or fake reversals cannot slip under Watch.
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
        val scamType = when {
            label == RiskLabel.Safe -> ScamType.None
            assessment.primaryScamType != ScamType.None -> assessment.primaryScamType
            else -> ScamType.GeneralScam
        }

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
            "TinyBERT INT8 + local scam rules"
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
            source = source,
            scamType = scamType
        )
    }

    fun fallbackAnalysis(text: String): FraudAnalysis {
        val assessment = evaluate(text)
        val score = (if (assessment.totalPoints == 0) 10 else assessment.totalPoints).coerceIn(0, 100)
        val label = labelForScore(score)
        val scamType = if (label == RiskLabel.Safe) ScamType.None else assessment.primaryScamType.let {
            if (it == ScamType.None) ScamType.GeneralScam else it
        }
        val prob = score / 100f
        return FraudAnalysis(
            input = text,
            fraudProbability = prob,
            safeProbability = 1f - prob,
            score = score,
            label = label,
            latencyMs = 0L,
            tags = assessment.tags.ifEmpty { listOf("Checked with risk rules; AI model unavailable") },
            source = "Risk-signal rules",
            scamType = scamType
        )
    }

    fun labelForScore(score: Int): RiskLabel = when {
        score >= 75 -> RiskLabel.Danger
        score >= 45 -> RiskLabel.Watch
        else -> RiskLabel.Safe
    }
}
