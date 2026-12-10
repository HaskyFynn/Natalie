package com.example.momoguard

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.StringReader
import java.util.Locale

/**
 * Benchmarks production [RiskSignalScorer], [ScamTextNormalizer], and [BertWordPieceTokenizer]
 * against every row of `guard_unified_dataset.csv` and writes a summary report to
 * `docs/dataset_benchmark_report.md`.
 */
class DatasetBenchmarkTest {

    private data class DatasetRow(
        val id: String,
        val rawText: String,
        val label: Int,
        val fraudType: String,
        val source: String,
        val tier: String
    )

    private data class BucketStats(
        var total: Int = 0,
        var tp: Int = 0,
        var fp: Int = 0,
        var tn: Int = 0,
        var fn: Int = 0,
        var watchPos: Int = 0,
        var dangerPos: Int = 0
    ) {
        fun record(actualFraud: Boolean, predLabel: RiskLabel) {
            total++
            val predFraud = predLabel != RiskLabel.Safe
            when {
                actualFraud && predFraud -> {
                    tp++
                    if (predLabel == RiskLabel.Danger) dangerPos++ else watchPos++
                }
                !actualFraud && predFraud -> fp++
                !actualFraud && !predFraud -> tn++
                else -> fn++
            }
        }

        val precision: Double get() = if (tp + fp == 0) 0.0 else tp.toDouble() / (tp + fp)
        val recall: Double get() = if (tp + fn == 0) 0.0 else tp.toDouble() / (tp + fn)
        val f1: Double get() = if (precision + recall == 0.0) 0.0 else 2 * precision * recall / (precision + recall)
        val fpr: Double get() = if (fp + tn == 0) 0.0 else fp.toDouble() / (fp + tn)
    }

    @Test
    fun benchmarkRulesAndTokenizerOnUnifiedDataset() {
        val datasetFile = locateProjectFile("guard_unified_dataset.csv")
        assumeTrue("guard_unified_dataset.csv not present", datasetFile != null && datasetFile.exists())
        val rows = parseCsv(datasetFile!!)
        assertTrue("Expected dataset rows > 1000, found ${rows.size}", rows.size > 1000)

        val overall = BucketStats()
        val byTier = linkedMapOf<String, BucketStats>()
        val bySource = linkedMapOf<String, BucketStats>()
        val byFraudType = linkedMapOf<String, BucketStats>()
        val scamTypeByFraudType = linkedMapOf<String, MutableMap<ScamType, Int>>()

        val momoFalsePositives = mutableListOf<Triple<DatasetRow, FraudAnalysis, String>>()
        val generalFalsePositives = mutableListOf<Triple<DatasetRow, FraudAnalysis, String>>()
        val momoFalseNegativesByType = linkedMapOf<String, MutableList<Pair<DatasetRow, FraudAnalysis>>>()

        // Also check tokenizer [UNK] rate before/after normalization on a representative sample.
        val vocabFile = locateProjectFile("app/src/main/assets/vocab.txt")
        val tokenizer = vocabFile?.takeIf { it.exists() }?.inputStream()?.use {
            BertWordPieceTokenizer.fromVocabStream(it, MomoGuardAnalyzer.MAX_SEQUENCE_LENGTH, lowercase = true)
        }
        var totalTokens = 0L
        var unkTokens = 0L

        for (row in rows) {
            val analysis = RiskSignalScorer.fallbackAnalysis(row.rawText)
            val actualFraud = row.label == 1

            overall.record(actualFraud, analysis.label)
            byTier.getOrPut(row.tier) { BucketStats() }.record(actualFraud, analysis.label)
            bySource.getOrPut(row.source) { BucketStats() }.record(actualFraud, analysis.label)
            byFraudType.getOrPut(row.fraudType) { BucketStats() }.record(actualFraud, analysis.label)

            val stMap = scamTypeByFraudType.getOrPut(row.fraudType) { linkedMapOf() }
            stMap[analysis.scamType] = (stMap[analysis.scamType] ?: 0) + 1

            if (!actualFraud && analysis.label != RiskLabel.Safe) {
                val entry = Triple(row, analysis, analysis.tags.joinToString("; "))
                if (row.tier == "momo_specific") {
                    if (momoFalsePositives.size < 25) momoFalsePositives += entry
                } else {
                    if (generalFalsePositives.size < 15) generalFalsePositives += entry
                }
            } else if (actualFraud && analysis.label == RiskLabel.Safe && row.tier == "momo_specific") {
                val bucket = momoFalseNegativesByType.getOrPut(row.fraudType) { mutableListOf() }
                val sig = row.rawText.take(45)
                if (bucket.size < 8 && bucket.none { it.first.rawText.take(45) == sig }) {
                    bucket += (row to analysis)
                }
            }

            if (tokenizer != null) {
                val normalized = ScamTextNormalizer.normalizeForTokenizer(row.rawText)
                val encoded = tokenizer.encode(normalized)
                for (i in encoded.inputIds.indices) {
                    if (encoded.attentionMask[i] == 0L) break
                    val id = encoded.inputIds[i]
                    if (id == 101L || id == 102L) continue
                    totalTokens++
                    if (id == 100L) unkTokens++
                }
            }
        }

        val report = buildString {
            appendLine("# MoMoGuard 2.0 — Dataset Benchmark Report (`RiskSignalScorer` + `ScamTextNormalizer`)")
            appendLine()
            appendLine("- **Dataset:** `guard_unified_dataset.csv` (${rows.size} rows parsed)")
            val totalFraud = rows.count { it.label == 1 }
            val totalLegit = rows.count { it.label == 0 }
            appendLine("- **Class split:** $totalFraud fraud (${pct(totalFraud, rows.size)}) / $totalLegit legitimate (${pct(totalLegit, rows.size)})")
            if (totalTokens > 0L) {
                appendLine("- **Tokenizer `[UNK]` rate (after `normalizeForTokenizer` + lowercase/accent-strip):** $unkTokens / $totalTokens (${fmt(unkTokens * 100.0 / totalTokens)}%)")
            }
            appendLine()
            appendLine("## 1. Overall & By Tier")
            appendLine("| Slice | Rows | TP (Watch / Danger) | FP | TN | FN | Precision | Recall | F1 | FPR |")
            appendLine("|---|---:|---|---:|---:|---:|---:|---:|---:|---:|")
            appendLine(formatRow("**Overall**", overall))
            byTier.forEach { (k, v) -> appendLine(formatRow("tier: `$k`", v)) }
            appendLine()
            appendLine("## 2. By Source")
            appendLine("| Source | Rows | TP (Watch / Danger) | FP | TN | FN | Precision | Recall | F1 | FPR |")
            appendLine("|---|---:|---|---:|---:|---:|---:|---:|---:|---:|")
            bySource.forEach { (k, v) -> appendLine(formatRow("`$k`", v)) }
            appendLine()
            appendLine("## 3. By `fraud_type` (with Predicted `ScamType` Breakdown)")
            appendLine("| `fraud_type` | Rows | Caught (TP) | Missed (FN) | FP | Recall | Top Predicted `ScamType`s |")
            appendLine("|---|---:|---:|---:|---:|---:|---|")
            byFraudType.entries.sortedByDescending { it.value.total }.forEach { (ft, stats) ->
                val topTypes = scamTypeByFraudType[ft].orEmpty()
                    .entries
                    .sortedByDescending { it.value }
                    .take(3)
                    .joinToString(", ") { "${it.key.name}:${it.value}" }
                val rec = if (stats.tp + stats.fn == 0) "—" else "${fmt(stats.recall * 100)}%"
                appendLine("| `$ft` | ${stats.total} | ${stats.tp} | ${stats.fn} | ${stats.fp} | $rec | $topTypes |")
            }
            appendLine()
            appendLine("## 4. Sample `momo_specific` False Positives (${byTier["momo_specific"]?.fp ?: 0} total)")
            if (momoFalsePositives.isEmpty()) {
                appendLine("_None! 0 false positives on legitimate MoMo messages._")
            } else {
                momoFalsePositives.forEach { (row, analysis, tags) ->
                    appendLine("- `[id=${row.id}, ${row.source}]` **${analysis.label}/${analysis.scamType}** ($tags): `${sanitize(row.rawText)}`")
                }
            }
            appendLine()
            appendLine("## 5. Sample `momo_specific` False Negatives by `fraud_type` (${byTier["momo_specific"]?.fn ?: 0} total)")
            if (momoFalseNegativesByType.isEmpty()) {
                appendLine("_None! 100% recall on `momo_specific` scams._")
            } else {
                momoFalseNegativesByType.forEach { (ft, entries) ->
                    appendLine("### `$ft`")
                    entries.forEach { (row, _) ->
                        appendLine("- `[id=${row.id}, ${row.source}]`: `${sanitize(row.rawText)}`")
                    }
                }
            }
            appendLine()
            appendLine("## 6. Sample `general` (public_uci) False Positives (${byTier["general"]?.fp ?: 0} total)")
            if (generalFalsePositives.isEmpty()) {
                appendLine("_None._")
            } else {
                generalFalsePositives.forEach { (row, analysis, tags) ->
                    appendLine("- `[id=${row.id}]` **${analysis.label}/${analysis.scamType}** ($tags): `${sanitize(row.rawText)}`")
                }
            }
        }

        val reportFile = File(datasetFile.parentFile, "docs/dataset_benchmark_report.md")
        reportFile.parentFile?.mkdirs()
        reportFile.writeText(report)

        // Guardrails: keep legitimate MoMo deposit false-positive rate very low.
        val momoStats = byTier["momo_specific"]
        if (momoStats != null) {
            assertTrue(
                "Expected momo_specific FPR < 2%, was ${fmt(momoStats.fpr * 100)}%",
                momoStats.fpr < 0.02
            )
        }
    }

    private fun formatRow(name: String, s: BucketStats): String {
        return "| $name | ${s.total} | ${s.tp} (${s.watchPos}W / ${s.dangerPos}D) | ${s.fp} | ${s.tn} | ${s.fn} | " +
            "${fmt(s.precision * 100)}% | ${fmt(s.recall * 100)}% | ${fmt(s.f1 * 100)}% | ${fmt(s.fpr * 100)}% |"
    }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.2f", v)

    private fun pct(part: Int, total: Int): String = if (total == 0) "0%" else "${fmt(part * 100.0 / total)}%"

    private fun sanitize(text: String): String =
        text.replace("\r", " ").replace("\n", " ").replace("`", "'").take(180)

    private fun locateProjectFile(relativePath: String): File? {
        val candidates = listOf(
            File(relativePath),
            File("..", relativePath),
            File("../..", relativePath)
        )
        return candidates.firstOrNull { it.exists() }
    }

    /** RFC-4180 CSV parser supporting quoted fields containing commas, escaped quotes, and newlines. */
    private fun parseCsv(file: File): List<DatasetRow> {
        val content = file.readText(Charsets.UTF_8)
        val reader = StringReader(content)
        val records = mutableListOf<List<String>>()
        val currentRecord = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false

        while (true) {
            val ch = reader.read()
            if (ch == -1) {
                if (field.isNotEmpty() || currentRecord.isNotEmpty()) {
                    currentRecord += field.toString()
                    records += currentRecord.toList()
                }
                break
            }
            val c = ch.toChar()
            if (inQuotes) {
                if (c == '"') {
                    reader.mark(1)
                    val next = reader.read()
                    if (next == '"'.code) {
                        field.append('"')
                    } else {
                        inQuotes = false
                        if (next != -1) reader.reset()
                    }
                } else {
                    field.append(c)
                }
            } else {
                when (c) {
                    '"' -> inQuotes = true
                    ',' -> {
                        currentRecord += field.toString()
                        field.clear()
                    }
                    '\r' -> Unit
                    '\n' -> {
                        currentRecord += field.toString()
                        field.clear()
                        if (currentRecord.size > 1 || currentRecord.firstOrNull()?.isNotBlank() == true) {
                            records += currentRecord.toList()
                        }
                        currentRecord.clear()
                    }
                    else -> field.append(c)
                }
            }
        }

        if (records.size <= 1) return emptyList()
        val header = records.first().mapIndexed { idx, col -> col.trim().removePrefix("\uFEFF") to idx }.toMap()
        val idIdx = header["id"] ?: 0
        val textIdx = header["raw_text"] ?: 1
        val labelIdx = header["label"] ?: 2
        val typeIdx = header["fraud_type"] ?: 3
        val sourceIdx = header["source"] ?: 4
        val tierIdx = header["tier"] ?: 5

        return records.drop(1).mapNotNull { cols ->
            val rawText = cols.getOrNull(textIdx)?.trim().orEmpty()
            val label = cols.getOrNull(labelIdx)?.trim()?.toIntOrNull() ?: return@mapNotNull null
            if (rawText.isEmpty()) return@mapNotNull null
            DatasetRow(
                id = cols.getOrNull(idIdx).orEmpty(),
                rawText = rawText,
                label = label,
                fraudType = cols.getOrNull(typeIdx)?.trim().orEmpty().ifBlank { "unknown" },
                source = cols.getOrNull(sourceIdx)?.trim().orEmpty().ifBlank { "unknown" },
                tier = cols.getOrNull(tierIdx)?.trim().orEmpty().ifBlank { "unknown" }
            )
        }
    }
}
