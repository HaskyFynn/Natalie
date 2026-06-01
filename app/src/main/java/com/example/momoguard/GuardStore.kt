package com.example.momoguard

import android.content.Context
import android.provider.Telephony
import org.json.JSONArray
import org.json.JSONObject

enum class MessageDirection {
    Incoming,
    Outgoing
}

data class GuardMessage(
    val id: Long,
    val timestamp: Long,
    val sender: String,
    val address: String,
    val body: String,
    val direction: MessageDirection,
    val label: RiskLabel? = null,
    val score: Int? = null,
    val tags: List<String> = emptyList(),
    val simulated: Boolean = false
)

data class GuardCall(
    val id: Long,
    val timestamp: Long,
    val number: String,
    val knownContact: Boolean,
    val type: RecentCallType = RecentCallType.Unknown
)

data class ConversationSummary(
    val address: String,
    val title: String,
    val preview: String,
    val timestamp: Long,
    val lastIncomingLabel: RiskLabel?,
    val lastIncomingScore: Int?,
    val contact: GuardContact?,
    val lastMessageSimulated: Boolean
)

object GuardStore {
    private const val prefsName = "momoguard_store"
    private const val messagesKey = "messages"
    private const val callsKey = "calls"
    private const val maxMessages = 120
    private const val maxCalls = 30
    private const val duplicateMessageWindowMs = 120_000L

    fun saveIncomingMessage(context: Context, message: GuardMessage) {
        val messages = loadStoredMessages(context).toMutableList()
        messages.add(0, message)
        writeMessages(context, messages.take(maxMessages))
    }

    fun saveOutgoingMessage(context: Context, address: String, body: String) {
        val messages = loadStoredMessages(context).toMutableList()
        messages.add(
            0,
            GuardMessage(
                id = System.currentTimeMillis(),
                timestamp = System.currentTimeMillis(),
                sender = PhoneDirectory.displayName(context, address),
                address = address,
                body = body,
                direction = MessageDirection.Outgoing,
                simulated = false
            )
        )
        writeMessages(context, messages.take(maxMessages))
    }

    fun loadAllMessages(context: Context): List<GuardMessage> {
        val stored = loadStoredMessages(context)
        val system = loadSystemMessages(context, stored)
        val merged = (system + stored.filter { local ->
            local.simulated || system.none { systemMessage -> messageDuplicate(systemMessage, local) }
        }).sortedBy { it.timestamp }
        return merged
    }

    fun hasLocalMessages(context: Context): Boolean = loadStoredMessages(context).isNotEmpty()

    fun loadConversationSummaries(context: Context, filter: String = ""): List<ConversationSummary> {
        val grouped = loadAllMessages(context)
            .groupBy { PhoneDirectory.normalizeAddress(it.address) }
            .mapNotNull { (_, messages) ->
                val sorted = messages.sortedBy { it.timestamp }
                val last = sorted.lastOrNull() ?: return@mapNotNull null
                val lastIncoming = sorted.lastOrNull { it.direction == MessageDirection.Incoming && it.label != null }
                val contact = PhoneDirectory.findContact(context, last.address)
                val title = contact?.name ?: last.sender.ifBlank { last.address }
                ConversationSummary(
                    address = last.address,
                    title = title,
                    preview = last.body.replace(Regex("\\s+"), " ").trim(),
                    timestamp = last.timestamp,
                    lastIncomingLabel = lastIncoming?.label,
                    lastIncomingScore = lastIncoming?.score,
                    contact = contact,
                    lastMessageSimulated = last.simulated
                )
            }
            .sortedByDescending { it.timestamp }

        if (filter.isBlank()) return grouped
        return grouped.filter {
            it.title.contains(filter, ignoreCase = true) ||
                it.preview.contains(filter, ignoreCase = true) ||
                it.address.contains(filter, ignoreCase = true)
        }
    }

    fun loadConversation(context: Context, address: String): List<GuardMessage> {
        val normalized = PhoneDirectory.normalizeAddress(address)
        return loadAllMessages(context)
            .filter { PhoneDirectory.normalizeAddress(it.address) == normalized }
            .sortedBy { it.timestamp }
    }

    fun clearMessages(context: Context) {
        prefs(context).edit().remove(messagesKey).apply()
    }

    fun saveCall(context: Context, call: GuardCall) {
        val calls = loadCalls(context).toMutableList()
        calls.add(0, call)
        val limited = calls.take(maxCalls)
        prefs(context).edit().putString(callsKey, JSONArray().apply {
            limited.forEach { item ->
                put(
                    JSONObject()
                        .put("id", item.id)
                        .put("timestamp", item.timestamp)
                        .put("number", item.number)
                        .put("knownContact", item.knownContact)
                        .put("type", item.type.name)
                )
            }
        }.toString()).apply()
    }

    fun saveCallIfFresh(context: Context, call: GuardCall, freshnessWindowMs: Long = 4_000L) {
        val normalized = PhoneDirectory.normalizeAddress(call.number)
        val duplicate = loadCalls(context).any { existing ->
            PhoneDirectory.normalizeAddress(existing.number) == normalized &&
                kotlin.math.abs(existing.timestamp - call.timestamp) <= freshnessWindowMs
        }
        if (!duplicate) {
            saveCall(context, call)
        }
    }

    fun loadCalls(context: Context): List<GuardCall> {
        val raw = prefs(context).getString(callsKey, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                add(
                    GuardCall(
                        id = item.optLong("id"),
                        timestamp = item.optLong("timestamp"),
                        number = item.optString("number", "Unknown"),
                        knownContact = item.optBoolean("knownContact"),
                        type = parseRecentCallType(item.optString("type"))
                    )
                )
            }
        }
    }

    private fun loadSystemMessages(context: Context, storedMessages: List<GuardMessage>): List<GuardMessage> {
        val projection = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.TYPE
        )

        return runCatching {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                projection,
                null,
                null,
                "${Telephony.Sms.DATE} DESC"
            )?.use { cursor ->
                val idIndex = cursor.getColumnIndexOrThrow(Telephony.Sms._ID)
                val addressIndex = cursor.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                val bodyIndex = cursor.getColumnIndexOrThrow(Telephony.Sms.BODY)
                val dateIndex = cursor.getColumnIndexOrThrow(Telephony.Sms.DATE)
                val typeIndex = cursor.getColumnIndexOrThrow(Telephony.Sms.TYPE)

                buildList {
                    while (cursor.moveToNext() && size < maxMessages) {
                        val type = cursor.getInt(typeIndex)
                        val direction = when (type) {
                            Telephony.TextBasedSmsColumns.MESSAGE_TYPE_INBOX -> MessageDirection.Incoming
                            Telephony.TextBasedSmsColumns.MESSAGE_TYPE_SENT,
                            Telephony.TextBasedSmsColumns.MESSAGE_TYPE_OUTBOX,
                            Telephony.TextBasedSmsColumns.MESSAGE_TYPE_QUEUED -> MessageDirection.Outgoing
                            else -> null
                        } ?: continue

                        val rawAddress = cursor.getString(addressIndex).orEmpty()
                        val normalizedAddress = PhoneDirectory.findContact(context, rawAddress)?.address ?: rawAddress
                        val timestamp = cursor.getLong(dateIndex)
                        val body = cursor.getString(bodyIndex).orEmpty()
                        if (body.isBlank()) continue
                        val localMatch = storedMessages.firstOrNull { stored ->
                            stored.direction == direction &&
                                PhoneDirectory.normalizeAddress(stored.address) == PhoneDirectory.normalizeAddress(normalizedAddress) &&
                                stored.body == body &&
                                kotlin.math.abs(stored.timestamp - timestamp) <= duplicateMessageWindowMs
                        }

                        add(
                            GuardMessage(
                                id = cursor.getLong(idIndex),
                                timestamp = timestamp,
                                sender = PhoneDirectory.displayName(context, normalizedAddress),
                                address = normalizedAddress,
                                body = body,
                                direction = direction,
                                label = localMatch?.label,
                                score = localMatch?.score,
                                tags = localMatch?.tags.orEmpty(),
                                simulated = false
                            )
                        )
                    }
                }
            }.orEmpty()
        }.getOrDefault(emptyList())
    }

    private fun messageDuplicate(first: GuardMessage, second: GuardMessage): Boolean {
        return first.direction == second.direction &&
            PhoneDirectory.normalizeAddress(first.address) == PhoneDirectory.normalizeAddress(second.address) &&
            first.body == second.body &&
            kotlin.math.abs(first.timestamp - second.timestamp) <= duplicateMessageWindowMs
    }

    private fun loadStoredMessages(context: Context): List<GuardMessage> {
        val raw = prefs(context).getString(messagesKey, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                add(
                    GuardMessage(
                        id = item.optLong("id"),
                        timestamp = item.optLong("timestamp"),
                        sender = item.optString("sender", "Unknown"),
                        address = item.optString("address", item.optString("sender", "Unknown")),
                        body = item.optString("body"),
                        direction = parseDirection(item.optString("direction")),
                        label = parseRiskLabel(item.optString("label")),
                        score = if (item.has("score")) item.optInt("score") else null,
                        tags = readTags(item.optJSONArray("tags")),
                        simulated = item.optBoolean("simulated", false)
                    )
                )
            }
        }
    }

    private fun writeMessages(context: Context, messages: List<GuardMessage>) {
        prefs(context).edit().putString(messagesKey, JSONArray().apply {
            messages.forEach { item ->
                put(
                    JSONObject()
                        .put("id", item.id)
                        .put("timestamp", item.timestamp)
                        .put("sender", item.sender)
                        .put("address", item.address)
                        .put("body", item.body)
                        .put("direction", item.direction.name)
                        .put("label", item.label?.name)
                        .put("score", item.score)
                        .put("simulated", item.simulated)
                        .put("tags", JSONArray(item.tags))
                )
            }
        }.toString()).apply()
    }

    private fun parseDirection(raw: String): MessageDirection {
        return runCatching { MessageDirection.valueOf(raw) }.getOrDefault(MessageDirection.Incoming)
    }

    private fun parseRecentCallType(raw: String): RecentCallType {
        return runCatching { RecentCallType.valueOf(raw) }.getOrDefault(RecentCallType.Unknown)
    }

    private fun parseRiskLabel(raw: String?): RiskLabel? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return runCatching { RiskLabel.valueOf(raw) }.getOrNull()
    }

    private fun readTags(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                add(array.optString(index))
            }
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
}
