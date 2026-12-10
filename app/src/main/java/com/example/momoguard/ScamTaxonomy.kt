package com.example.momoguard

import androidx.annotation.DrawableRes
import java.util.Locale

/**
 * Local Ghanaian mobile-money scam categories (Proposal 3: Name the Local Scam Type) paired with
 * threat-specific Danger icons (Proposal 1: Fight Warning Fatigue).
 *
 * Replaces abstract percentage scores ("82%") with scam names users immediately recognize in
 * English or Twi, while keeping the constant MoMoGuard shield identity alongside the threat icon.
 */
enum class ScamType(
    val labelEn: String,
    val labelTwi: String,
    val headlineEn: String,
    val headlineTwi: String,
    val ruleEn: String,
    val ruleTwi: String,
    @DrawableRes val dangerIconRes: Int
) {
    PinOrOtpRequest(
        labelEn = "PIN or OTP request",
        labelTwi = "PIN anaa OTP bisa",
        headlineEn = "Stop — PIN or OTP request",
        headlineTwi = "Gyae — Wɔrebisa wo PIN anaa OTP",
        ruleEn = "No real MTN or Telecel agent will ever ask for your PIN or OTP. Hang up now.",
        ruleTwi = "MTN anaa Telecel adwumayɛni paa biara remmisa wo PIN anaa OTP da. Twa frɛ no seesei.",
        dangerIconRes = R.drawable.ic_hand_stop
    ),
    FakeTelcoClaim(
        labelEn = "Fake telco claim",
        labelTwi = "Telco anaa Bank nnaadaa",
        headlineEn = "Fake telco or bank claim",
        headlineTwi = "Ɛnyɛ MTN, Telecel anaa Bank paa",
        ruleEn = "No real MTN or Telecel agent will call from a personal number for your PIN or cash-out approval. Hang up and call 100.",
        ruleTwi = "MTN anaa Telecel adwumayɛni paa biara remfa nɔma foforɔ mmrɛ wo mmisa wo PIN. Twa frɛ no na frɛ 100.",
        dangerIconRes = R.drawable.ic_phone_fake
    ),
    FakeReversal(
        labelEn = "Fake Reversal",
        labelTwi = "Sika San-Mane Nnaadaa",
        headlineEn = "Fake reversal trap",
        headlineTwi = "Sika san-mane nnaadaa",
        ruleEn = "Check your real MoMo balance first. Never dial a code or approve a cash-out for a caller.",
        ruleTwi = "Hwɛ wo MoMo sika ankasa mu ansa. Mmmɔ code biara na mpene sika yi so mma obiara.",
        dangerIconRes = R.drawable.ic_warning
    ),
    FakePrize(
        labelEn = "Fake Prize",
        labelTwi = "Akyɛdeɛ Nnaadaa",
        headlineEn = "Fake prize or promo",
        headlineTwi = "Akyɛdeɛ anaa promo nnaadaa",
        ruleEn = "Real promotions never ask for a fee, PIN, or code to claim a prize. Ignore this request.",
        ruleTwi = "Akyɛdeɛ paa biara mmisa wo sika, PIN, anaa code da. Gyae frɛ anaa krataa yi.",
        dangerIconRes = R.drawable.ic_warning
    ),
    FamilyEmergency(
        labelEn = "Family Emergency",
        labelTwi = "Abusua Ahohiahia Nnaadaa",
        headlineEn = "Unverified family emergency",
        headlineTwi = "Abusua ahohiahia a wɔnhwɛɛ mu",
        ruleEn = "Scammers pretend to be family in trouble. Hang up and call your relative's saved number first.",
        ruleTwi = "Nsisiifoɔ taa yɛ wɔn ho sɛ abusuafoɔ a wɔwɔ ahohiahia mu. Twa frɛ no na frɛ wo busuani nɔma a woasie no.",
        dangerIconRes = R.drawable.ic_warning
    ),
    SimBlockThreat(
        labelEn = "SIM Block Threat",
        labelTwi = "SIM Twa Huna",
        headlineEn = "Fake SIM or account block threat",
        headlineTwi = "SIM anaa MoMo twa huna nnaadaa",
        ruleEn = "Networks never unlock a SIM or MoMo wallet by asking for your PIN or a link. Hang up and call 100.",
        ruleTwi = "MTN anaa Telecel mmisa wo PIN anaa link sɛ wɔretwa wo SIM da. Twa frɛ no na frɛ 100.",
        dangerIconRes = R.drawable.ic_phone_fake
    ),
    GeneralScam(
        labelEn = "Likely Scam",
        labelTwi = "Nsisi Sɛnkyerɛnne",
        headlineEn = "Likely MoMo scam",
        headlineTwi = "Ɛtumi yɛ MoMo nsisi",
        ruleEn = "No real MTN or Telecel agent will ever ask for your PIN or tell you to approve a cash-out.",
        ruleTwi = "MTN anaa Telecel adwumayɛni paa biara remmisa wo PIN na ɔrenka sɛ pene sika yi so da.",
        dangerIconRes = R.drawable.ic_danger
    ),
    None(
        labelEn = "",
        labelTwi = "",
        headlineEn = "",
        headlineTwi = "",
        ruleEn = "No real MTN or Telecel agent will ever ask for your PIN or tell you to approve a cash-out.",
        ruleTwi = "MTN anaa Telecel adwumayɛni paa biara remmisa wo PIN na ɔrenka sɛ pene sika yi so da.",
        dangerIconRes = R.drawable.ic_shield_check
    );

    fun label(twi: Boolean): String = if (twi) labelTwi else labelEn

    fun headline(twi: Boolean): String = if (twi) headlineTwi else headlineEn

    fun rule(twi: Boolean): String = if (twi) ruleTwi else ruleEn

    companion object {
        const val CATEGORICAL_RULE_EN =
            "No real MTN or Telecel agent will ever ask for your PIN or tell you to approve a cash-out."
        const val CATEGORICAL_RULE_TWI =
            "MTN anaa Telecel adwumayɛni paa biara remmisa wo PIN na ɔrenka sɛ pene sika yi so da."

        fun fromNameOrNull(raw: String?): ScamType? {
            if (raw.isNullOrBlank()) return null
            return runCatching { valueOf(raw) }.getOrNull()
        }
    }
}

/**
 * Cleans Ghanaian MoMo SMS text into fixed canonical tokens before scoring/classification
 * (Proposal 3, inspired by Salifu & Nantogmah, 2026).
 */
object ScamTextNormalizer {

    private val ussdRegex = Regex("\\*\\d{2,4}(?:\\*[0-9*]+)*#")
    private val amountRegex = Regex(
        "(?i)\\b(?:ghs|ghc|gh¢|gh₵|cedis?)\\s*\\d{1,3}(?:,\\d{3})*(?:\\.\\d{1,2})?\\b|" +
            "(?i)\\b(?:ghs|ghc|gh¢|gh₵|cedis?)\\s*\\d+(?:[.,]\\d{1,2})?\\b|" +
            "(?i)\\b\\d{1,3}(?:,\\d{3})*(?:\\.\\d{1,2})?\\s*(?:ghs|ghc|gh¢|gh₵|cedis?)\\b|" +
            "(?i)\\b\\d+(?:[.,]\\d{1,2})?\\s*(?:ghs|ghc|gh¢|gh₵|cedis?)\\b|" +
            "₵\\s*\\d{1,3}(?:,\\d{3})*(?:\\.\\d{1,2})?|₵\\s*\\d+(?:[.,]\\d{1,2})?"
    )
    private val phoneRegex = Regex(
        "(?<!\\w)(?:\\+?233[\\s-]?\\d{2}[\\s-]?\\d{3}[\\s-]?\\d{4}|0\\d{2}[\\s-]?\\d{3}[\\s-]?\\d{4})(?!\\w)"
    )
    private val multiSpaceRegex = Regex("\\s+")

    /** Replaces GHS/GHC amounts, USSD codes, and phone numbers with fixed canonical tokens. */
    fun normalize(raw: String): String {
        val step1 = ussdRegex.replace(raw, " [USSD] ")
        val step2 = amountRegex.replace(step1, " [AMOUNT] ")
        val step3 = phoneRegex.replace(step2, " [PHONE] ")
        return multiSpaceRegex.replace(step3, " ").trim()
    }

    /**
     * Produces WordPiece-friendly cleaned text for TinyBERT ONNX (replacing bracketed tokens with
     * lowercase vocabulary words so BERT's tokenizer does not map them to [UNK]).
     */
    fun normalizeForTokenizer(raw: String): String {
        return normalize(raw)
            .replace("[AMOUNT]", "amount")
            .replace("[PHONE]", "phone")
            .replace("[USSD]", "ussd")
            .lowercase(Locale.US)
    }
}

/**
 * Tiered call-warning visibility policy (Proposal 1: Fight Warning Fatigue).
 *
 * - Safe / saved contact: invisible by default (no pop-up, no handle), with an opt-in pilot flag
 *   to compare against showing a quiet Safe confirmation during pilot drills.
 * - Unknown / Watch: quiet edge handle only (never interrupts the call screen).
 * - High-confidence Danger: interrupting top alert varied by [ScamType].
 */
object WarningFatiguePolicy {

    enum class CallUiTier {
        Invisible,
        QuietHandleOnly,
        InterruptingAlert
    }

    fun decideCallUi(
        label: RiskLabel,
        knownContact: Boolean,
        showSafeConfirmationForPilot: Boolean = false
    ): CallUiTier {
        return when {
            label == RiskLabel.Danger -> CallUiTier.InterruptingAlert
            knownContact || label == RiskLabel.Safe -> {
                if (showSafeConfirmationForPilot) CallUiTier.QuietHandleOnly else CallUiTier.Invisible
            }
            else -> CallUiTier.QuietHandleOnly
        }
    }
}
