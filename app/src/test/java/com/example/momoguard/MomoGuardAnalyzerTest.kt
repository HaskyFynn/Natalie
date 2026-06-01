package com.example.momoguard

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
    fun tokenizerPreservesSavedCaseSensitiveBehavior() {
        val tokenizer = tokenizerWith("urgent")

        val encoded = tokenizer.encode("URGENT")

        assertArrayEquals(longArrayOf(101L, 100L, 102L), encoded.inputIds.take(3).toLongArray())
    }

    private fun tokenizerWith(vararg extraTokens: String): BertWordPieceTokenizer {
        val baseTokens = MutableList(103) { "[unused$it]" }
        baseTokens[0] = "[PAD]"
        baseTokens[100] = "[UNK]"
        baseTokens[101] = "[CLS]"
        baseTokens[102] = "[SEP]"
        val vocab = (baseTokens + extraTokens).joinToString(separator = "\n")

        return BertWordPieceTokenizer.fromVocabStream(
            stream = vocab.byteInputStream(),
            maxLength = MomoGuardAnalyzer.MAX_SEQUENCE_LENGTH,
            lowercase = false
        )
    }
}
