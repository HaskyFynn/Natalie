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
        "\\b(reversal|reversd|reversa|reverse\\s+(the\\s+)?(money|cash|transfer|transaction|it)|" +
            "wrong\\s+(transfer|transaction)|erroneous\\s+transfer|mistaken\\s+transfer|" +
            "wrong\\s+number.{0,40}\\b(send|money|cash|momo|return|reverse|transfer|credit|\\[amount])|" +
            "wrongly\\s+(credited|sent|deposited)|" +
            "sent\\s+(you\\s+)?(by\\s+)?mistake|" +
            "send\\s+(it|the\\s+money|cash)?\\s*back|" +
            "send\\s+give\\s+me|to\\s+cancel\\s+transaction|" +
            "refund\\s+of\\s+.{0,24}\\bpending)\\b"
    )
    private val fakeCashInPattern = Regex(
        "\\b(reicevied|rèiceved|recived|recieved|paymant|paymnt|curenbalan|currentbalanace|" +
            "avaliablebalnece|avilabale|avilablebance|aaliblebalan|balnece|transation|transsaction)\\b|" +
            "balanc[èéφΦ]|çùrrént|" +
            "\\b(current\\s+)?balance\\s+(unavailable|error)\\b|" +
            "\\bfee\\s*\\(\\.{3,}\\)|" +
            "\\(deposit\\)\\.0\\s+e-?levy|" +
            "\\bcurrent\\s+balance\\s*(?:ghs|ghc)\\s*(?:ghs|ghc|error|\\.?\\s*available\\s+balance)\\b|" +
            "\\bavailable\\s+balance\\s*(?:ghs|ghc)\\s*(?:ghs|ghc|error|transaction|id|\\.|\\z)"
    )
    private val zeroBalanceDepositPattern = Regex(
        "\\bcash\\s+in\\s+received\\b.{0,140}\\bcurrent\\s+balance\\s*:?\\s*(?:ghs|ghc)\\s*0\\.00\\s+available\\s+balance\\s*:?\\s*(?:ghs|ghc)\\s*0\\.00\\b|" +
            "\\b(current|available)\\s+balance\\s*:?\\s*(?:ghc\\s+ghs|ghs\\s+ghc|ghs\\s+ghs|ghc\\s+ghc)\\b"
    )
    private val receiptBalancesPattern = Regex(
        "\\bcurrent\\s+balance\\s*:?\\s*(?:ghs|ghc)\\s*(\\d+(?:[.,]\\d{1,2})?)\\b.{0,12}\\bavailable\\s+balance\\s*:?\\s*(?:ghs|ghc)\\s*(\\d+(?:[.,]\\d{1,2})?)\\b"
    )
    private val simBlockPattern = Regex(
        "\\b(sim|line|wallet|momo\\s+account|mobile\\s*money\\s+(account|service)|account|acount|momo\\s+pin|mm\\s+pin)\\b.{0,45}" +
            "\\b(block(ed)?|bloked|suspend(ed)?|deactivat(ed|e)|lock(ed)?|terminat(ed|e)|disconnect(ed)?|" +
            "restrict(ed)?|frozen|limited|closure|permanent\\s+block|under\\s+(review|investigation)|exceeded\\s+limit)\\b|" +
            "\\b(block(ed)?|bloked|suspend(ed)?|deactivat(ed|e)|restrict(ed)?)\\b.{0,24}\\b(sim|momo|wallet|line|account|acount)\\b|" +
            "\\bpermanent\\s+block\\b"
    )
    private val telcoImpersonationPattern = Regex(
        "\\b(mtn|m\\.t\\.n|telecel|vodafone|airteltigo|at\\s+money|mobile\\s+money|momo)\\s+" +
            "(agent|staff|office|customer\\s+care|support|official|head\\s*office|head\\s*department|" +
            "department|security|notice|help\\s+desk|promo\\s+center)\\b|" +
            "\\bverification\\s+center\\b|" +
            "\\b(flagged\\s+for\\s+(fraud|suspicious|unusual)\\s*(activity)?|" +
            "unauthorized\\s+(access|withdrawal|login)|" +
            "debit\\s+card\\s+has\\s+been\\s+compromised|" +
            "account\\s+has\\s+been\\s+credited\\s+with\\s+\\[amount].{0,24}\\bverify\\s+(at|by)\\b|" +
            "attempted\\s+to\\s+withdraw\\s+from\\s+your\\s+(momo|account|wallet)|" +
            "new\\s+device\\s+logged\\s+into\\s+your\\s+(momo|account|wallet)|" +
            "confirm\\s+the\\s+deposit\\s+of\\s+.{0,32}\\b(reply|call)\\b|" +
            "(transfer|transaction)\\s+.{0,24}\\bpending\\b.{0,45}\\b(approve|call|complete)\\b|" +
            "failure\\s+to\\s+(confirm|verify)\\s+your\\s+(identity|details).{0,35}\\b(loss\\s+of\\s+funds|block|frozen))\\b"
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
    private val phishingContextPattern = Regex(
        "\\b(momo|mobile\\s*money|mtn|telecel|vodafone|airteltigo|wallet|account|profile|statement|verify|confirm|update|upgrade|suspend|suspension)\\b"
    )
    private val urgencyPattern = Regex(
        "\\b(urgent(ly)?|immediately|right\\s+now|blocked|bloked|suspended|locked|deactivated|frozen|prosecution|legal\\s+action)\\b|" +
            "\\bwithin\\s+\\d+\\s*(min|mins|minutes|hr|hrs|hour|hours)\\b"
    )
    private val rewardPattern = Regex(
        "\\b(prize|bonus|cashback|reward|won(?!['’]t)|win\\s+\\[amount]|winner|lottery|jackpot|congratulations|free\\s+data|claim\\s+your|promo\\s+winner|promo\\s+center|special\\s+promo|surprise\\s+package)\\b"
    )

    private val rules: List<SignalRule> = listOf(
        SignalRule("security_code", 45, "Requests a PIN, OTP, security code, or cash-out approval", ScamType.PinOrOtpRequest, securityCodePattern),
        SignalRule("apk_link", 45, "Links to an installable APK file", ScamType.GeneralScam, apkLinkPattern),
        SignalRule("fake_reversal", 45, "Mentions a fake reversal, wrong credit, or send-back request", ScamType.FakeReversal, reversalPattern),
        SignalRule("fake_cash_in", 45, "Looks like a forged or tampered MoMo deposit alert", ScamType.FakeReversal, fakeCashInPattern),
        SignalRule("sim_block", 45, "Threatens a SIM or MoMo account block", ScamType.SimBlockThreat, simBlockPattern),
        SignalRule("family_emergency", 45, "Urgent money plea claiming to be family (Maame/Sister/Sika)", ScamType.FamilyEmergency, familyEmergencyPattern),
        SignalRule("telco_impersonation", 45, "Impersonates MTN, Telecel, MoMo, or bank staff/alerts", ScamType.FakeTelcoClaim, telcoImpersonationPattern),
        SignalRule("ussd_prompt", 30, "Asks you to dial a USSD code (*170#)", ScamType.FakeReversal, ussdPattern),
        SignalRule("reward_bait", 45, "Fake prize or promotion claim", ScamType.FakePrize, rewardPattern),
        SignalRule("urgency", 25, "Uses urgency or account pressure", ScamType.GeneralScam, urgencyPattern),
        SignalRule("external_link", 20, "Contains an external link", ScamType.GeneralScam, externalLinkPattern)
    )

    fun evaluate(text: String): RiskSignalAssessment {
        val rawLower = text.lowercase(Locale.US)
        val cleaned = ScamTextNormalizer.normalize(text)
        val normalized = cleaned.lowercase(Locale.US)
        val matched = mutableListOf<RiskSignalMatch>()
        var hasApk = false

        for (rule in rules) {
            if (rule.id == "external_link" && hasApk) continue
            val hit = if (rule.id == "fake_cash_in") {
                rule.pattern.containsMatchIn(normalized) ||
                    zeroBalanceDepositPattern.containsMatchIn(rawLower) ||
                    hasMismatchedReceiptBalances(rawLower)
            } else {
                rule.pattern.containsMatchIn(normalized)
            }
            if (hit) {
                if (rule.id == "apk_link") hasApk = true
                if (rule.id == "external_link" && phishingContextPattern.containsMatchIn(normalized)) {
                    matched += RiskSignalMatch(
                        "momo_phishing_link",
                        45,
                        "Phishing link asking to verify or update a MoMo/bank account",
                        ScamType.FakeTelcoClaim
                    )
                } else {
                    matched += RiskSignalMatch(rule.id, rule.points, rule.tag, rule.scamType)
                }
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

    private fun hasMismatchedReceiptBalances(rawLower: String): Boolean {
        val match = receiptBalancesPattern.find(rawLower) ?: return false
        val currentBal = match.groupValues[1].replace(",", "").toDoubleOrNull() ?: return false
        val availableBal = match.groupValues[2].replace(",", "").toDoubleOrNull() ?: return false
        return kotlin.math.abs(currentBal - availableBal) > 0.01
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
