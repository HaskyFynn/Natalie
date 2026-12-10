package com.example.momoguard

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MomoGuardAnalyzerTest {

    @Test
    fun tokenizerAddsSpecialTokensAndPadding() {
        val tokenizer = tokenizerWith("urgent", "pin")

        val encoded = tokenizer.encode("urgent pin")

        assertArrayEquals(longArrayOf(101L, 103L, 104L, 102L, 0L), encoded.inputIds.take(5).toLongArray())
        assertArrayEquals(longArrayOf(1L, 1L, 1L, 1L, 0L), encoded.attentionMask.take(5).toLongArray())
        assertEquals(MomoGuardAnalyzer.MAX_SEQUENCE_LENGTH, encoded.inputIds.size)
    }

    @Test
    fun tokenizerUsesWordPieces() {
        val tokenizer = tokenizerWith("mo", "##mo")

        val encoded = tokenizer.encode("momo")

        assertArrayEquals(longArrayOf(101L, 103L, 104L, 102L), encoded.inputIds.take(4).toLongArray())
    }

    @Test
    fun tokenizerLowercasesCapitalisedScamCues() {
        val tokenizer = tokenizerWith("urgent", "pin", "send", "mo", "##mo")

        val encoded = tokenizer.encode("URGENT Send MoMo PIN")

        // None of the tokens should collapse to [UNK] (100).
        assertArrayEquals(
            longArrayOf(101L, 103L, 105L, 106L, 107L, 104L, 102L),
            encoded.inputIds.take(7).toLongArray()
        )
    }

    @Test
    fun tokenizerStripsAccentsWhenLowercasing() {
        val tokenizer = tokenizerWith("cafe", "resume")

        val encoded = tokenizer.encode("Café Résumé")

        assertArrayEquals(longArrayOf(101L, 103L, 104L, 102L), encoded.inputIds.take(4).toLongArray())
    }

    @Test
    fun pinScamWithLowModelProbabilityEscalatesUsingRiskSignals() {
        // Reproduces Audit Slide 4: PIN-request scam where the model alone returned 31.7% (below Watch).
        val result = RiskSignalScorer.combine(
            input = "URGENT: Send your MoMo PIN immediately or your account will be blocked.",
            modelFraudProbability = 0.317f,
            latencyMs = 12L
        )

        assertEquals(RiskLabel.Danger, result.label)
        assertTrue("Expected score >= 75 but was ${result.score}", result.score >= 75)
        assertTrue(result.tags.any { it.contains("security code", ignoreCase = true) })
        assertTrue(result.tags.any { it.contains("urgency", ignoreCase = true) })
    }

    @Test
    fun benignMessageStaysSafeWhenNoSignalsMatch() {
        val result = RiskSignalScorer.combine(
            input = "Hi sweetie, are you coming home for dinner?",
            modelFraudProbability = 0.08f,
            latencyMs = 10L
        )

        assertEquals(RiskLabel.Safe, result.label)
        assertEquals(8, result.score)
        assertEquals("TinyBERT ONNX INT8", result.source)
    }

    @Test
    fun singleUrgentWordAloneDoesNotCauseFalsePositive() {
        val result = RiskSignalScorer.combine(
            input = "Please call me now, it is urgent.",
            modelFraudProbability = 0.12f,
            latencyMs = 9L
        )

        assertEquals(RiskLabel.Safe, result.label)
        assertTrue("Expected score < 45 but was ${result.score}", result.score < 45)
    }

    @Test
    fun fakeReversalAndUssdPromptEscalateToDanger() {
        val result = RiskSignalScorer.combine(
            input = "Sorry I sent GHS 200 by mistake. Dial *170# to reverse the money immediately.",
            modelFraudProbability = 0.35f,
            latencyMs = 11L
        )

        assertEquals(RiskLabel.Danger, result.label)
        assertTrue(result.tags.any { it.contains("reversal", ignoreCase = true) })
        assertTrue(result.tags.any { it.contains("USSD", ignoreCase = true) })
    }

    @Test
    fun apkDownloadLinkIsFlaggedDirectly() {
        val result = RiskSignalScorer.fallbackAnalysis(
            "Download the new MTN update here: https://mtn-promo.example/update.apk"
        )

        assertEquals(RiskLabel.Watch, result.label)
        assertTrue(result.tags.any { it.contains("APK", ignoreCase = true) })
    }

    private fun tokenizerWith(vararg extraTokens: String, lowercase: Boolean = true): BertWordPieceTokenizer {
        val baseTokens = MutableList(103) { "[unused$it]" }
        baseTokens[0] = "[PAD]"
        baseTokens[100] = "[UNK]"
        baseTokens[101] = "[CLS]"
        baseTokens[102] = "[SEP]"
        val vocab = (baseTokens + extraTokens).joinToString(separator = "\n")

        return BertWordPieceTokenizer.fromVocabStream(
            stream = vocab.byteInputStream(),
            maxLength = MomoGuardAnalyzer.MAX_SEQUENCE_LENGTH,
            lowercase = lowercase
        )
    }
}
