package com.example.momoguard

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OnnxValue
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import android.content.Context
import android.os.SystemClock
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Locale
import kotlin.math.exp
import kotlin.math.roundToInt

data class FraudAnalysis(
    val input: String,
    val fraudProbability: Float,
    val safeProbability: Float,
    val score: Int,
    val label: RiskLabel,
    val latencyMs: Long,
    val tags: List<String>,
    val source: String = "TinyBERT ONNX INT8"
)

enum class RiskLabel(val displayName: String) {
    Safe("Low risk"),
    Watch("Watch closely"),
    Danger("High risk")
}

data class AnalyzerStatus(
    val ready: Boolean,
    val title: String,
    val detail: String
)

class MomoGuardAnalyzer(private val context: Context) : Closeable {
    private val initLock = Any()
    private var initialized = false
    private lateinit var environment: OrtEnvironment
    private lateinit var session: OrtSession
    private lateinit var tokenizer: BertWordPieceTokenizer

    fun warmUp(): AnalyzerStatus {
        return try {
            ensureReady()
            AnalyzerStatus(
                ready = true,
                title = "On-device AI ready",
                detail = "TinyBERT INT8 model loaded from app assets"
            )
        } catch (exception: Exception) {
            AnalyzerStatus(
                ready = false,
                title = "AI model unavailable",
                detail = exception.message ?: "Unable to initialize the on-device model"
            )
        }
    }

    fun analyze(text: String): FraudAnalysis {
        val cleanText = text.trim()
        require(cleanText.isNotEmpty()) { "Text is required for model analysis." }

        ensureReady()

        val encoded = tokenizer.encode(cleanText)
        val inputIdsTensor = OnnxTensor.createTensor(environment, arrayOf(encoded.inputIds))
        val attentionMaskTensor = OnnxTensor.createTensor(environment, arrayOf(encoded.attentionMask))
        val tokenTypeIdsTensor = OnnxTensor.createTensor(environment, arrayOf(encoded.tokenTypeIds))
        var result: OrtSession.Result? = null

        return try {
            val startedAt = SystemClock.elapsedRealtimeNanos()
            val inputs = mapOf(
                "input_ids" to inputIdsTensor,
                "attention_mask" to attentionMaskTensor,
                "token_type_ids" to tokenTypeIdsTensor
            )

            result = session.run(inputs)
            val logits = extractLogits(result?.get(0))
            val probabilities = softmax(logits)
            val fraudProbability = probabilities.getOrElse(1) { 0f }
            val safeProbability = probabilities.getOrElse(0) { 1f - fraudProbability }
            val latencyMs = (SystemClock.elapsedRealtimeNanos() - startedAt) / 1_000_000
            val score = (fraudProbability * 100f).roundToInt().coerceIn(0, 100)
            val label = when {
                fraudProbability >= 0.75f -> RiskLabel.Danger
                fraudProbability >= 0.45f -> RiskLabel.Watch
                else -> RiskLabel.Safe
            }

            FraudAnalysis(
                input = cleanText,
                fraudProbability = fraudProbability,
                safeProbability = safeProbability,
                score = score,
                label = label,
                latencyMs = latencyMs,
                tags = riskTags(cleanText, fraudProbability)
            )
        } catch (exception: OrtException) {
            throw IllegalStateException("TinyBERT inference failed: ${exception.message}", exception)
        } finally {
            result?.close()
            inputIdsTensor.close()
            attentionMaskTensor.close()
            tokenTypeIdsTensor.close()
        }
    }

    private fun ensureReady() {
        if (initialized) return

        synchronized(initLock) {
            if (initialized) return

            environment = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions().apply {
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            val modelFile = copyAssetToInternalFile(MODEL_ASSET)
            session = environment.createSession(modelFile.absolutePath, options)
            tokenizer = context.assets.open(VOCAB_ASSET).use {
                BertWordPieceTokenizer.fromVocabStream(
                    stream = it,
                    maxLength = MAX_SEQUENCE_LENGTH,
                    lowercase = false
                )
            }
            initialized = true
        }
    }

    private fun copyAssetToInternalFile(assetName: String): File {
        val modelDir = File(context.filesDir, "momoguard-models").apply {
            if (!exists()) mkdirs()
        }
        val outFile = File(modelDir, assetName)
        if (outFile.exists() && outFile.length() > 0L) return outFile

        context.assets.open(assetName).use { input ->
            FileOutputStream(outFile).use { output ->
                input.copyTo(output)
            }
        }
        return outFile
    }

    private fun extractLogits(value: OnnxValue?): FloatArray {
        val rawValue = value?.value ?: throw IllegalStateException("Model did not return logits.")
        return when (rawValue) {
            is FloatArray -> rawValue
            is Array<*> -> {
                val row = rawValue.firstOrNull()
                when (row) {
                    is FloatArray -> row
                    is Array<*> -> row.map { (it as Number).toFloat() }.toFloatArray()
                    else -> throw IllegalStateException("Unexpected logits row type: ${row?.javaClass?.name}")
                }
            }
            else -> throw IllegalStateException("Unexpected logits type: ${rawValue.javaClass.name}")
        }
    }

    private fun softmax(logits: FloatArray): FloatArray {
        val max = logits.maxOrNull() ?: 0f
        val exps = logits.map { exp((it - max).toDouble()) }
        val sum = exps.sum().takeIf { it > 0.0 } ?: 1.0
        return exps.map { (it / sum).toFloat() }.toFloatArray()
    }

    private fun riskTags(text: String, fraudProbability: Float): List<String> {
        val normalized = text.lowercase(Locale.US)
        val tags = mutableListOf<String>()

        if (fraudProbability >= 0.75f) tags += "AI detected a strong fraud pattern"
        if (Regex("\\b(pin|otp|password|code)\\b").containsMatchIn(normalized)) {
            tags += "Requests a private security code"
        }
        if (Regex("\\b(urgent|immediately|now|blocked|suspended|locked)\\b").containsMatchIn(normalized)) {
            tags += "Uses urgency or account pressure"
        }
        if (Regex("\\b(prize|bonus|cashback|reward|won)\\b").containsMatchIn(normalized)) {
            tags += "Mentions reward or promotion language"
        }
        if (Regex("(https?://|www\\.)").containsMatchIn(normalized)) {
            tags += "Contains an external link"
        }

        return tags.ifEmpty {
            when {
                fraudProbability >= 0.45f -> listOf("AI confidence is mixed; verify independently")
                else -> listOf("No major fraud pattern detected")
            }
        }
    }

    override fun close() {
        if (!initialized) return
        session.close()
        initialized = false
    }

    companion object {
        private const val MODEL_ASSET = "model_int8.onnx"
        private const val VOCAB_ASSET = "vocab.txt"
        internal const val MAX_SEQUENCE_LENGTH = 128
    }
}

data class EncodedText(
    val inputIds: LongArray,
    val attentionMask: LongArray,
    val tokenTypeIds: LongArray
)

internal class BertWordPieceTokenizer private constructor(
    private val vocab: Map<String, Int>,
    private val maxLength: Int,
    private val lowercase: Boolean
) {
    fun encode(text: String): EncodedText {
        val tokenIds = mutableListOf(clsTokenId)

        for (token in basicTokenize(text)) {
            for (pieceId in wordPieceIds(token)) {
                if (tokenIds.size >= maxLength - 1) break
                tokenIds += pieceId
            }
            if (tokenIds.size >= maxLength - 1) break
        }

        tokenIds += sepTokenId

        val inputIds = LongArray(maxLength) { padTokenId.toLong() }
        val attentionMask = LongArray(maxLength) { 0L }
        val tokenTypeIds = LongArray(maxLength) { 0L }

        tokenIds.take(maxLength).forEachIndexed { index, id ->
            inputIds[index] = id.toLong()
            attentionMask[index] = 1L
        }

        return EncodedText(inputIds, attentionMask, tokenTypeIds)
    }

    private fun basicTokenize(text: String): List<String> {
        val cleaned = buildString {
            text.forEach { char ->
                when {
                    isControl(char) -> Unit
                    isWhitespace(char) -> append(' ')
                    else -> append(char)
                }
            }
        }.let { value ->
            if (lowercase) value.lowercase(Locale.US) else value
        }

        return cleaned
            .trim()
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
            .flatMap(::splitOnPunctuation)
    }

    private fun splitOnPunctuation(token: String): List<String> {
        val parts = mutableListOf<String>()
        val current = StringBuilder()

        token.forEach { char ->
            if (isPunctuation(char)) {
                if (current.isNotEmpty()) {
                    parts += current.toString()
                    current.clear()
                }
                parts += char.toString()
            } else {
                current.append(char)
            }
        }

        if (current.isNotEmpty()) parts += current.toString()
        return parts
    }

    private fun wordPieceIds(token: String): List<Int> {
        if (token.length > MAX_INPUT_CHARS_PER_WORD) return listOf(unkTokenId)

        val pieces = mutableListOf<Int>()
        var start = 0

        while (start < token.length) {
            var end = token.length
            var currentPiece: String? = null

            while (start < end) {
                val candidate = if (start == 0) {
                    token.substring(start, end)
                } else {
                    "##${token.substring(start, end)}"
                }

                if (vocab.containsKey(candidate)) {
                    currentPiece = candidate
                    break
                }
                end--
            }

            if (currentPiece == null) return listOf(unkTokenId)

            pieces += vocab.getValue(currentPiece)
            start = end
        }

        return pieces
    }

    private fun isWhitespace(char: Char): Boolean {
        return char == ' ' || char == '\n' || char == '\t' || char == '\r' || Character.getType(char) == Character.SPACE_SEPARATOR.toInt()
    }

    private fun isControl(char: Char): Boolean {
        if (char == '\t' || char == '\n' || char == '\r') return false
        val type = Character.getType(char)
        return type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt()
    }

    private fun isPunctuation(char: Char): Boolean {
        val code = char.code
        if ((code in 33..47) || (code in 58..64) || (code in 91..96) || (code in 123..126)) {
            return true
        }
        val type = Character.getType(char)
        return type == Character.CONNECTOR_PUNCTUATION.toInt() ||
            type == Character.DASH_PUNCTUATION.toInt() ||
            type == Character.START_PUNCTUATION.toInt() ||
            type == Character.END_PUNCTUATION.toInt() ||
            type == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.OTHER_PUNCTUATION.toInt()
    }

    companion object {
        private const val MAX_INPUT_CHARS_PER_WORD = 100
        private const val padTokenId = 0
        private const val unkTokenId = 100
        private const val clsTokenId = 101
        private const val sepTokenId = 102

        fun fromVocabStream(
            stream: InputStream,
            maxLength: Int,
            lowercase: Boolean
        ): BertWordPieceTokenizer {
            val vocab = stream.bufferedReader().useLines { lines ->
                lines
                    .mapIndexed { index, token -> token to index }
                    .toMap()
            }
            return BertWordPieceTokenizer(vocab, maxLength, lowercase)
        }
    }
}
