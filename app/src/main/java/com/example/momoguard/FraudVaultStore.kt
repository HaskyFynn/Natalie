package com.example.momoguard

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class VaultStatus(val displayName: String) {
    Trusted("Trusted"),
    Watch("Watch"),
    Blocked("Blocked")
}

enum class VaultEvidenceType {
    Message,
    Call,
    Pattern,
    UserAction,
    Simulation
}

data class VaultEvidence(
    val timestamp: Long,
    val type: VaultEvidenceType,
    val score: Int,
    val detail: String
)

data class FraudVaultRecord(
    val address: String,
    val displayName: String,
    val status: VaultStatus,
    val reputationScore: Int,
    val reportCount: Int,
    val createdAt: Long,
    val updatedAt: Long,
    val evidence: List<VaultEvidence>
)

data class VaultReputation(
    val status: VaultStatus,
    val score: Int,
    val reportCount: Int,
    val evidenceCount: Int,
    val latestReason: String
)

object FraudVaultStore {
    private const val prefsName = "momoguard_fraud_vault"
    private const val recordsKey = "records"
    private const val maxRecords = 250
    private const val maxEvidencePerRecord = 16
    private val lock = Any()

    fun loadAll(context: Context): List<FraudVaultRecord> = synchronized(lock) {
        loadRecords(context).sortedByDescending { it.updatedAt }
    }

    fun find(context: Context, address: String): FraudVaultRecord? = synchronized(lock) {
        val key = keyFor(address)
        loadRecords(context).firstOrNull { keyFor(it.address) == key }
    }

    fun reputation(context: Context, address: String): VaultReputation? {
        return find(context, address)?.toReputation()
    }

    fun isBlocked(context: Context, address: String): Boolean {
        return reputation(context, address)?.status == VaultStatus.Blocked
    }

    fun isTrusted(context: Context, address: String): Boolean {
        return reputation(context, address)?.status == VaultStatus.Trusted
    }

    fun markTrusted(context: Context, address: String, displayName: String, reason: String) {
        setStatus(context, address, displayName, VaultStatus.Trusted, reason)
    }

    fun markWatch(context: Context, address: String, displayName: String, reason: String) {
        setStatus(context, address, displayName, VaultStatus.Watch, reason)
    }

    fun block(context: Context, address: String, displayName: String, reason: String) {
        setStatus(context, address, displayName, VaultStatus.Blocked, reason)
    }

    fun remove(context: Context, address: String) = synchronized(lock) {
        val key = keyFor(address)
        val updated = loadRecords(context).filterNot { keyFor(it.address) == key }
        writeRecords(context, updated)
    }

    fun recordIncomingMessage(
        context: Context,
        address: String,
        displayName: String,
        analysis: FraudAnalysis,
        timestamp: Long,
        simulated: Boolean
    ) {
        if (analysis.label == RiskLabel.Safe && find(context, address) == null) return
        val type = if (simulated) VaultEvidenceType.Simulation else VaultEvidenceType.Message
        val detail = buildString {
            append(analysis.score)
            append("% message risk")
            analysis.tags.firstOrNull()?.let { append(": ").append(it) }
        }
        addAutomatedEvidence(context, address, displayName, type, analysis.score, detail, timestamp)
    }

    fun recordPattern(
        context: Context,
        address: String,
        displayName: String,
        pattern: CrossChannelPattern,
        timestamp: Long
    ) {
        addAutomatedEvidence(
            context = context,
            address = address,
            displayName = displayName,
            type = VaultEvidenceType.Pattern,
            score = pattern.spamScore,
            detail = pattern.detail,
            timestamp = timestamp
        )
    }

    fun recordIncomingCall(
        context: Context,
        address: String,
        displayName: String,
        timestamp: Long,
        pattern: CrossChannelPattern?
    ) {
        val existing = find(context, address)
        if (existing == null && pattern == null) return
        addAutomatedEvidence(
            context = context,
            address = address,
            displayName = displayName,
            type = VaultEvidenceType.Call,
            score = pattern?.spamScore ?: existing?.reputationScore ?: 0,
            detail = pattern?.detail ?: "Incoming call from a number already in the fraud vault.",
            timestamp = timestamp
        )
    }

    private fun setStatus(
        context: Context,
        address: String,
        displayName: String,
        status: VaultStatus,
        reason: String
    ) = synchronized(lock) {
        if (address.isBlank()) return@synchronized
        val now = System.currentTimeMillis()
        val records = loadRecords(context).toMutableList()
        val key = keyFor(address)
        val index = records.indexOfFirst { keyFor(it.address) == key }
        val existing = records.getOrNull(index)
        val actionScore = when (status) {
            VaultStatus.Trusted -> 0
            VaultStatus.Watch -> 60
            VaultStatus.Blocked -> 100
        }
        val evidence = VaultEvidence(now, VaultEvidenceType.UserAction, actionScore, reason)
        val updated = FraudVaultRecord(
            address = existing?.address ?: address,
            displayName = displayName.ifBlank { existing?.displayName ?: address },
            status = status,
            reputationScore = when (status) {
                VaultStatus.Trusted -> minOf(existing?.reputationScore ?: 0, 20)
                VaultStatus.Watch -> maxOf(existing?.reputationScore ?: 0, 60)
                VaultStatus.Blocked -> 100
            },
            reportCount = when (status) {
                VaultStatus.Trusted -> existing?.reportCount ?: 0
                VaultStatus.Watch, VaultStatus.Blocked -> (existing?.reportCount ?: 0) + 1
            },
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
            evidence = listOf(evidence) + existing?.evidence.orEmpty().take(maxEvidencePerRecord - 1)
        )
        if (index >= 0) records[index] = updated else records.add(updated)
        writeRecords(context, records.sortedByDescending { it.updatedAt }.take(maxRecords))
    }

    private fun addAutomatedEvidence(
        context: Context,
        address: String,
        displayName: String,
        type: VaultEvidenceType,
        score: Int,
        detail: String,
        timestamp: Long
    ) = synchronized(lock) {
        if (address.isBlank()) return@synchronized
        val records = loadRecords(context).toMutableList()
        val key = keyFor(address)
        val index = records.indexOfFirst { keyFor(it.address) == key }
        val existing = records.getOrNull(index)
        val status = existing?.status ?: VaultStatus.Watch
        val updated = FraudVaultRecord(
            address = existing?.address ?: address,
            displayName = displayName.ifBlank { existing?.displayName ?: address },
            status = status,
            reputationScore = when (status) {
                VaultStatus.Trusted -> maxOf(existing?.reputationScore ?: 0, score).coerceAtMost(100)
                VaultStatus.Watch -> maxOf(existing?.reputationScore ?: 55, score).coerceAtMost(100)
                VaultStatus.Blocked -> 100
            },
            reportCount = existing?.reportCount ?: 0,
            createdAt = existing?.createdAt ?: timestamp,
            updatedAt = timestamp,
            evidence = listOf(VaultEvidence(timestamp, type, score.coerceIn(0, 100), detail)) +
                existing?.evidence.orEmpty().take(maxEvidencePerRecord - 1)
        )
        if (index >= 0) records[index] = updated else records.add(updated)
        writeRecords(context, records.sortedByDescending { it.updatedAt }.take(maxRecords))
    }

    private fun FraudVaultRecord.toReputation(): VaultReputation {
        val decisionScore = when (status) {
            VaultStatus.Trusted -> reputationScore.coerceAtMost(20)
            VaultStatus.Watch -> reputationScore.coerceAtLeast(55)
            VaultStatus.Blocked -> 100
        }
        return VaultReputation(
            status = status,
            score = decisionScore,
            reportCount = reportCount,
            evidenceCount = evidence.size,
            latestReason = evidence.firstOrNull()?.detail.orEmpty()
        )
    }

    private fun loadRecords(context: Context): List<FraudVaultRecord> {
        val raw = prefs(context).getString(recordsKey, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val address = item.optString("address")
                if (address.isBlank()) continue
                add(
                    FraudVaultRecord(
                        address = address,
                        displayName = item.optString("displayName", address),
                        status = parseStatus(item.optString("status")),
                        reputationScore = item.optInt("reputationScore", 55).coerceIn(0, 100),
                        reportCount = item.optInt("reportCount", 0).coerceAtLeast(0),
                        createdAt = item.optLong("createdAt"),
                        updatedAt = item.optLong("updatedAt"),
                        evidence = readEvidence(item.optJSONArray("evidence"))
                    )
                )
            }
        }
    }

    private fun writeRecords(context: Context, records: List<FraudVaultRecord>) {
        val array = JSONArray()
        records.forEach { record ->
            array.put(
                JSONObject()
                    .put("address", record.address)
                    .put("displayName", record.displayName)
                    .put("status", record.status.name)
                    .put("reputationScore", record.reputationScore)
                    .put("reportCount", record.reportCount)
                    .put("createdAt", record.createdAt)
                    .put("updatedAt", record.updatedAt)
                    .put("evidence", JSONArray().apply {
                        record.evidence.forEach { evidence ->
                            put(
                                JSONObject()
                                    .put("timestamp", evidence.timestamp)
                                    .put("type", evidence.type.name)
                                    .put("score", evidence.score)
                                    .put("detail", evidence.detail)
                            )
                        }
                    })
            )
        }
        prefs(context).edit().putString(recordsKey, array.toString()).apply()
    }

    private fun readEvidence(array: JSONArray?): List<VaultEvidence> {
        if (array == null) return emptyList()
        return buildList {
            for (index in 0 until minOf(array.length(), maxEvidencePerRecord)) {
                val item = array.optJSONObject(index) ?: continue
                add(
                    VaultEvidence(
                        timestamp = item.optLong("timestamp"),
                        type = parseEvidenceType(item.optString("type")),
                        score = item.optInt("score").coerceIn(0, 100),
                        detail = item.optString("detail")
                    )
                )
            }
        }
    }

    private fun parseStatus(raw: String): VaultStatus {
        return runCatching { VaultStatus.valueOf(raw) }.getOrDefault(VaultStatus.Watch)
    }

    private fun parseEvidenceType(raw: String): VaultEvidenceType {
        return runCatching { VaultEvidenceType.valueOf(raw) }.getOrDefault(VaultEvidenceType.Pattern)
    }

    private fun keyFor(address: String): String = PhoneDirectory.normalizeAddress(address)

    private fun prefs(context: Context) = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
}
