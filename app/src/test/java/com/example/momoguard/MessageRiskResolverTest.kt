package com.example.momoguard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageRiskResolverTest {

    @Test
    fun routineOfficialTelecelMessageIsCalibratedDownToSafe() {
        val officialSender = GuardContact(
            id = 7,
            name = "Telecel Cash",
            address = "telecelcash",
            colorHex = "#EF4444",
            initials = "TC",
            trusted = true,
            type = ContactType.OfficialSender
        )
        val modelAnalysis = fakeAnalysis(score = 82, label = RiskLabel.Danger)

        val result = MessageRiskResolver.calibrateForSender(
            senderContact = officialSender,
            text = "Your Telecel Cash transaction of GHS 45.00 to 024XXXXXXX was successful. Fee GHS 0.45. Ref TXN240618.",
            modelAnalysis = modelAnalysis
        )

        assertEquals(RiskLabel.Safe, result.label)
        assertTrue(result.score <= 18)
        assertEquals("Sender-calibrated ensemble", result.source)
    }

    @Test
    fun spoofedOfficialMessageStillStaysHighRisk() {
        val officialSender = GuardContact(
            id = 7,
            name = "Telecel Cash",
            address = "telecelcash",
            colorHex = "#EF4444",
            initials = "TC",
            trusted = true,
            type = ContactType.OfficialSender
        )
        val modelAnalysis = fakeAnalysis(score = 18, label = RiskLabel.Safe)

        val result = MessageRiskResolver.calibrateForSender(
            senderContact = officialSender,
            text = "Your Telecel Cash account is blocked. Click https://fake.example and enter your OTP now to restore access.",
            modelAnalysis = modelAnalysis
        )

        assertEquals(RiskLabel.Danger, result.label)
        assertTrue(result.score >= 75)
        assertTrue(result.tags.any { it.contains("spoofed", ignoreCase = true) })
    }

    @Test
    fun blockedSenderOverridesSafeModelResult() {
        val result = MessageRiskResolver.calibrateForVault(
            fakeAnalysis(score = 8, label = RiskLabel.Safe),
            reputation(VaultStatus.Blocked, score = 100)
        )

        assertEquals(RiskLabel.Danger, result.label)
        assertTrue(result.score >= 96)
        assertTrue(result.tags.any { it.contains("blocked", ignoreCase = true) })
    }

    @Test
    fun watchedSenderCreatesVisibleWarningFloor() {
        val result = MessageRiskResolver.calibrateForVault(
            fakeAnalysis(score = 12, label = RiskLabel.Safe),
            reputation(VaultStatus.Watch, score = 62)
        )

        assertEquals(RiskLabel.Watch, result.label)
        assertEquals(62, result.score)
    }

    @Test
    fun trustedSenderCalibratesOrdinaryFalsePositiveDown() {
        val result = MessageRiskResolver.calibrateForVault(
            fakeAnalysis(score = 58, label = RiskLabel.Watch),
            reputation(VaultStatus.Trusted, score = 10)
        )

        assertEquals(RiskLabel.Safe, result.label)
        assertEquals(10, result.score)
    }

    @Test
    fun trustedSenderDoesNotSuppressStrongDangerSignal() {
        val result = MessageRiskResolver.calibrateForVault(
            fakeAnalysis(score = 91, label = RiskLabel.Danger),
            reputation(VaultStatus.Trusted, score = 0)
        )

        assertEquals(RiskLabel.Danger, result.label)
        assertEquals(91, result.score)
        assertTrue(result.tags.any { it.contains("still contains strong risk", ignoreCase = true) })
    }

    @Test
    fun repeatedUserReportsRaiseWatchEntryToDanger() {
        val result = MessageRiskResolver.calibrateForVault(
            fakeAnalysis(score = 25, label = RiskLabel.Safe),
            reputation(VaultStatus.Watch, score = 60, reportCount = 2)
        )

        assertEquals(RiskLabel.Danger, result.label)
        assertTrue(result.score >= 75)
    }

    private fun reputation(
        status: VaultStatus,
        score: Int,
        reportCount: Int = 0
    ): VaultReputation {
        return VaultReputation(
            status = status,
            score = score,
            reportCount = reportCount,
            evidenceCount = 1,
            latestReason = "Test evidence"
        )
    }

    private fun fakeAnalysis(score: Int, label: RiskLabel): FraudAnalysis {
        return FraudAnalysis(
            input = "sample",
            fraudProbability = score / 100f,
            safeProbability = 1f - (score / 100f),
            score = score,
            label = label,
            latencyMs = 4L,
            tags = listOf("Model result"),
            source = "TinyBERT ONNX INT8"
        )
    }
}
