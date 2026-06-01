package com.example.momoguard

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Color
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import java.util.Locale

data class GuardContact(
    val id: Int,
    val name: String,
    val address: String,
    val colorHex: String,
    val initials: String,
    val trusted: Boolean,
    val type: ContactType = ContactType.Personal
)

enum class ContactType {
    Personal,
    OfficialSender,
    Unknown
}

data class SeedThreadMessage(
    val address: String,
    val body: String,
    val direction: MessageDirection,
    val label: RiskLabel? = null,
    val score: Int? = null,
    val timestampOffsetMinutes: Long
)

object PhoneDirectory {
    private val builtInContacts: List<GuardContact> = listOf(
        GuardContact(1, "Mom", "+233241234567", "#EC4899", "M", true),
        GuardContact(2, "Dad", "+233209876543", "#8B5CF6", "D", true),
        GuardContact(3, "Kwame Asante", "+233552345678", "#3B82F6", "KA", true),
        GuardContact(4, "Ama Mensah", "+233243456789", "#F59E0B", "AM", true),
        GuardContact(5, "Bank of Ghana", "+233302661111", "#22C55E", "BG", true),
        GuardContact(6, "MTN Mobile Money", "mobilemoney", "#F59E0B", "MM", true, ContactType.OfficialSender),
        GuardContact(7, "Telecel Cash", "telecelcash", "#EF4444", "TC", true, ContactType.OfficialSender),
        GuardContact(8, "AirtelTigo Money", "airtelmoney", "#3B82F6", "AT", true, ContactType.OfficialSender),
        GuardContact(9, "Dr. Osei", "+233267890123", "#06B6D4", "DO", true),
        GuardContact(10, "Kofi (Work)", "+233556789012", "#A855F7", "K", true),
        GuardContact(11, "Abena Darko", "+233204567890", "#14B8A6", "AD", true),
        GuardContact(101, "Unknown", "+18005550199", "#EF4444", "?", false, ContactType.Unknown),
        GuardContact(102, "Unknown", "+233549998888", "#EF4444", "?", false, ContactType.Unknown),
        GuardContact(103, "Lottery Winner", "+442079460958", "#F59E0B", "LW", false, ContactType.Unknown),
        GuardContact(201, "Survey Center", "+233309990000", "#F59E0B", "SC", false, ContactType.Unknown),
        GuardContact(301, "Cash Reversal", "+233502679402", "#EF4444", "CR", false, ContactType.Unknown)
    )

    val seedMessages: List<SeedThreadMessage> = listOf(
        SeedThreadMessage("+233241234567", "Hi sweetie, are you coming home for dinner?", MessageDirection.Incoming, null, null, 235),
        SeedThreadMessage("+233241234567", "Yes Mom, I'll be there by 7.", MessageDirection.Outgoing, null, null, 232),
        SeedThreadMessage("+233241234567", "Great. I'm making jollof rice.", MessageDirection.Incoming, null, null, 230),
        SeedThreadMessage("+233552345678", "Hey, are we still meeting at the office today?", MessageDirection.Incoming, null, null, 610),
        SeedThreadMessage("+233552345678", "Yes, 2pm works for me.", MessageDirection.Outgoing, null, null, 606),
        SeedThreadMessage("+233552345678", "Perfect. I'll bring the project files.", MessageDirection.Incoming, null, null, 603),
        SeedThreadMessage("mobilemoney", "Your MoMo transaction of GHS 50.00 to 024XXXXXXX was successful. Fee: GHS 0.50. New Balance: GHS 1,245.30. Ref: TXN20260216001", MessageDirection.Incoming, RiskLabel.Safe, 5, 120),
        SeedThreadMessage("mobilemoney", "Thank you for using MTN Mobile Money.", MessageDirection.Incoming, RiskLabel.Safe, 3, 119),
        SeedThreadMessage("+233502679402", "Cash In received for GHS 300.00 from GOD IS LOVE ENT. Your balance is GHS 1,500.00. SORRY, this was a reversal. To keep the money, call 0502679402 immediately.", MessageDirection.Incoming, RiskLabel.Danger, 88, 75)
    )

    fun normalizeAddress(raw: String): String {
        return raw.lowercase(Locale.US)
            .replace(" ", "")
            .replace("-", "")
    }

    fun findContact(address: String): GuardContact? {
        val normalized = normalizeAddress(address)
        return builtInContacts.firstOrNull { normalizeAddress(it.address) == normalized }
    }

    fun findContact(context: Context, address: String): GuardContact? {
        if (address.isBlank()) return null
        val deviceContact = lookupDeviceContact(context, address)
        if (deviceContact != null) return deviceContact
        return findContact(address)
    }

    fun trustedContact(address: String): Boolean {
        return findContact(address)?.trusted == true
    }

    fun trustedContact(context: Context, address: String): Boolean {
        return findContact(context, address)?.trusted == true
    }

    fun displayName(address: String): String {
        return findContact(address)?.name ?: address
    }

    fun displayName(context: Context, address: String): String {
        return findContact(context, address)?.name ?: address
    }

    fun initials(address: String): String {
        return findContact(address)?.initials ?: deriveInitials(address)
    }

    fun initials(context: Context, address: String): String {
        return findContact(context, address)?.initials ?: deriveInitials(address)
    }

    fun color(address: String): Int {
        return Color.parseColor(findContact(address)?.colorHex ?: colorHexFor(address))
    }

    fun color(context: Context, address: String): Int {
        return Color.parseColor(findContact(context, address)?.colorHex ?: colorHexFor(address))
    }

    fun contactsOnly(): List<GuardContact> {
        return builtInContacts.filter { it.type != ContactType.Unknown }
    }

    fun contactsOnly(context: Context): List<GuardContact> {
        val deviceContacts = loadDeviceContacts(context)
        if (deviceContacts.isEmpty()) return contactsOnly()

        val officialSenders = builtInContacts.filter { it.type == ContactType.OfficialSender }
        val seenAddresses = deviceContacts.mapTo(mutableSetOf()) { normalizeAddress(it.address) }
        return buildList {
            addAll(deviceContacts)
            officialSenders.forEach { official ->
                if (seenAddresses.add(normalizeAddress(official.address))) {
                    add(official)
                }
            }
        }.sortedBy { it.name.lowercase(Locale.US) }
    }

    private fun loadDeviceContacts(context: Context): List<GuardContact> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return emptyList()
        }

        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone._ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )

        return runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} COLLATE NOCASE ASC"
            )?.use { cursor ->
                val seen = mutableSetOf<String>()
                buildList {
                    while (cursor.moveToNext()) {
                        val address = cursor.getString(cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)).orEmpty()
                        val normalized = normalizeAddress(address)
                        if (address.isBlank() || !seen.add(normalized)) continue
                        val name = cursor.getString(cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)).orEmpty()
                        add(
                            GuardContact(
                                id = cursor.getInt(cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone._ID)),
                                name = name.ifBlank { address },
                                address = address,
                                colorHex = colorHexFor(normalized),
                                initials = deriveInitials(name.ifBlank { address }),
                                trusted = true,
                                type = ContactType.Personal
                            )
                        )
                    }
                }
            }.orEmpty()
        }.getOrDefault(emptyList())
    }

    private fun lookupDeviceContact(context: Context, address: String): GuardContact? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        if (!address.any { it.isDigit() }) return null

        val uri = android.net.Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            android.net.Uri.encode(address)
        )
        val projection = arrayOf(
            ContactsContract.PhoneLookup._ID,
            ContactsContract.PhoneLookup.DISPLAY_NAME,
            ContactsContract.PhoneLookup.NUMBER
        )

        return runCatching {
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                cursor.toGuardContact()
            }
        }.getOrNull()
    }

    private fun Cursor.toGuardContact(): GuardContact {
        val id = getInt(getColumnIndexOrThrow(ContactsContract.PhoneLookup._ID))
        val name = getString(getColumnIndexOrThrow(ContactsContract.PhoneLookup.DISPLAY_NAME)).orEmpty()
        val address = getString(getColumnIndexOrThrow(ContactsContract.PhoneLookup.NUMBER)).orEmpty()
        return GuardContact(
            id = id,
            name = name.ifBlank { address },
            address = address,
            colorHex = colorHexFor(normalizeAddress(address)),
            initials = deriveInitials(name.ifBlank { address }),
            trusted = true,
            type = ContactType.Personal
        )
    }

    private fun deriveInitials(value: String): String {
        val words = value.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return "?"
        if (words.size == 1) return words.first().take(2).uppercase(Locale.US)
        return (words.first().take(1) + words.last().take(1)).uppercase(Locale.US)
    }

    private fun colorHexFor(seed: String): String {
        val palette = listOf(
            "#22C55E",
            "#3B82F6",
            "#F59E0B",
            "#A855F7",
            "#14B8A6",
            "#EC4899",
            "#F97316",
            "#06B6D4"
        )
        val index = kotlin.math.abs(seed.hashCode()) % palette.size
        return palette[index]
    }
}
