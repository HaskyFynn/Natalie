package com.example.momoguard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProposalsTest {

    // --- Proposal 1: Fight Warning Fatigue ---

    @Test
    fun warningFatiguePolicyKeepsSavedContactsInvisibleByDefault() {
        assertEquals(
            WarningFatiguePolicy.CallUiTier.Invisible,
            WarningFatiguePolicy.decideCallUi(
                label = RiskLabel.Safe,
                knownContact = true,
                showSafeConfirmationForPilot = false
            )
        )
        assertEquals(
            WarningFatiguePolicy.CallUiTier.QuietHandleOnly,
            WarningFatiguePolicy.decideCallUi(
                label = RiskLabel.Safe,
                knownContact = true,
                showSafeConfirmationForPilot = true
            )
        )
    }

    @Test
    fun warningFatiguePolicyShowsQuietHandleForWatchAndInterruptsOnlyForDanger() {
        assertEquals(
            WarningFatiguePolicy.CallUiTier.QuietHandleOnly,
            WarningFatiguePolicy.decideCallUi(label = RiskLabel.Watch, knownContact = false)
        )
        assertEquals(
            WarningFatiguePolicy.CallUiTier.InterruptingAlert,
            WarningFatiguePolicy.decideCallUi(label = RiskLabel.Danger, knownContact = false)
        )
    }

    @Test
    fun dangerIconsVaryByScamType() {
        assertEquals(R.drawable.ic_hand_stop, ScamType.PinOrOtpRequest.dangerIconRes)
        assertEquals(R.drawable.ic_phone_fake, ScamType.FakeTelcoClaim.dangerIconRes)
        assertEquals(R.drawable.ic_warning, ScamType.FakeReversal.dangerIconRes)
    }

    // --- Proposal 2: Act at the Decision Point ---

    @Test
    fun decisionPointMonitorMatchesDialerAndGhanaianMoMoAppsOnly() {
        assertTrue(DecisionPointMonitor.isHighRiskDecisionApp("com.google.android.dialer"))
        assertTrue(DecisionPointMonitor.isHighRiskDecisionApp("com.sh.smart.caller"))
        assertTrue(DecisionPointMonitor.isHighRiskDecisionApp("com.mtn.momo"))
        assertTrue(DecisionPointMonitor.isHighRiskDecisionApp("com.telecel.cash"))
        assertTrue(DecisionPointMonitor.isHighRiskDecisionApp("com.airteltigo.money"))

        assertFalse(DecisionPointMonitor.isHighRiskDecisionApp("com.example.momoguard"))
        assertFalse(DecisionPointMonitor.isHighRiskDecisionApp("com.whatsapp"))
        assertFalse(DecisionPointMonitor.isHighRiskDecisionApp("com.android.chrome"))
        assertFalse(DecisionPointMonitor.isHighRiskDecisionApp(""))
    }

    // --- Proposal 3: Clean Text + Name the Local Scam Type ---

    @Test
    fun normalizerReplacesAmountsPhoneNumbersAndUssdCodesWithFixedTokens() {
        val raw = "You wrongly credited GHS 450.00 to 0241234567. Dial *170# or call +233 50 267 9402 now."
        val normalized = ScamTextNormalizer.normalize(raw)

        assertTrue("Expected [AMOUNT] in: $normalized", normalized.contains("[AMOUNT]"))
        assertTrue("Expected [PHONE] in: $normalized", normalized.contains("[PHONE]"))
        assertTrue("Expected [USSD] in: $normalized", normalized.contains("[USSD]"))
        assertFalse(normalized.contains("450.00"))
        assertFalse(normalized.contains("*170#"))
        assertFalse(normalized.contains("0241234567"))
    }

    @Test
    fun localGhanaianPhrasesClassifyIntoNamedScamTypes() {
        val reversal = RiskSignalScorer.fallbackAnalysis(
            "Sorry boss I wrongly credited GHC 200 to your wallet, please send give me back now."
        )
        assertEquals(ScamType.FakeReversal, reversal.scamType)
        assertEquals("Fake Reversal", reversal.scamType.label(twi = false))
        assertTrue(reversal.scamType.label(twi = true).isNotBlank())

        val cashout = RiskSignalScorer.fallbackAnalysis(
            "MTN staff here, please do cashout approval immediately to clear the error."
        )
        assertEquals(ScamType.PinOrOtpRequest, cashout.scamType)
        assertEquals(RiskLabel.Danger, cashout.label)

        val simBlock = RiskSignalScorer.fallbackAnalysis(
            "Your SIM will be blocked within 10 minutes unless you verify at https://mtn-verify.example"
        )
        assertEquals(ScamType.SimBlockThreat, simBlock.scamType)

        val family = RiskSignalScorer.fallbackAnalysis(
            "Maame please I am at the hospital, send sika on this number urgently."
        )
        assertEquals(ScamType.FamilyEmergency, family.scamType)

        val prize = RiskSignalScorer.fallbackAnalysis(
            "Congratulations! You won a GHS 5000 MoMo prize, claim your reward now."
        )
        assertEquals(ScamType.FakePrize, prize.scamType)
    }

    // --- Proposal 4: One-Tap Callback ---

    @Test
    fun oneTapCallbackResolvesOfficialNca100ForGhanaianTelcosAndDialerForBank() {
        val mtn = OneTapCallbackHelper.resolveTarget(InCallGuardSidebar.Claim.Mtn, simOperatorName = "MTN-GH")
        assertNotNull(mtn)
        assertEquals("100", mtn?.dialNumber)
        assertEquals("Hang up and call MTN", mtn?.buttonTitleEn)
        assertTrue(mtn!!.subtitleEn.contains("100"))

        val crossNet = OneTapCallbackHelper.resolveTarget(InCallGuardSidebar.Claim.Telecel, simOperatorName = "MTN-GH")
        assertNotNull(crossNet)
        assertTrue(crossNet!!.subtitleEn.contains("your own network"))

        val bank = OneTapCallbackHelper.resolveTarget(InCallGuardSidebar.Claim.Bank)
        assertNotNull(bank)
        assertEquals("", bank?.dialNumber)
        assertFalse(bank!!.directCallSupported)

        assertNull(OneTapCallbackHelper.resolveTarget(InCallGuardSidebar.Claim.Relative))
        assertNull(OneTapCallbackHelper.resolveTarget(InCallGuardSidebar.Claim.Other))
    }
}
