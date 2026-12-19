package com.example.netscanner

import android.content.Context
import org.json.JSONObject

/** Ό,τι θυμόμαστε για μια συσκευή ανάμεσα στις σαρώσεις. */
data class SavedDevice(
    val ip: String,
    val firstSeen: Long,
    val lastSeen: Long,
    val lastName: String? = null,     // τελευταίο όνομα που βρήκαμε (mDNS/DNS)
    val kind: String? = null,         // τελευταίο DeviceKind, για όταν είναι εκτός σύνδεσης
    val customName: String? = null,   // όνομα που έδωσε ο χρήστης
    val notes: String? = null,
    val mac: String? = null,          // για Wake‑on‑LAN (το γράφει ο χρήστης ή βρέθηκε αυτόματα)
    val tracked: Boolean = false,     // εμφανίζεται στο «Ποιος είναι σπίτι»
)

/**
 * Αποθηκεύει τις συσκευές κάθε δικτύου στο κινητό (SharedPreferences, σε JSON).
 * Οι συσκευές αναγνωρίζονται από την IP τους, οπότε αν το router δώσει άλλη IP
 * σε μια συσκευή, θα φανεί ως καινούρια.
 */
class DeviceStore(context: Context) {

    private val prefs = context.getSharedPreferences("devices", Context.MODE_PRIVATE)

    fun load(networkId: String): Map<String, SavedDevice> {
        val raw = prefs.getString(networkId, null) ?: return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            root.keys().asSequence().associateWith { ip -> root.getJSONObject(ip).toDevice(ip) }
        }.getOrDefault(emptyMap())
    }

    fun save(networkId: String, devices: Map<String, SavedDevice>) {
        val root = JSONObject()
        devices.forEach { (ip, d) -> root.put(ip, d.toJson()) }
        prefs.edit().putString(networkId, root.toString()).apply()
    }
}

private fun SavedDevice.toJson() = JSONObject().apply {
    put("firstSeen", firstSeen)
    put("lastSeen", lastSeen)
    lastName?.let { put("lastName", it) }
    kind?.let { put("kind", it) }
    customName?.let { put("customName", it) }
    notes?.let { put("notes", it) }
    mac?.let { put("mac", it) }
    if (tracked) put("tracked", true)
}

private fun JSONObject.str(key: String): String? = if (has(key) && !isNull(key)) getString(key) else null

private fun JSONObject.toDevice(ip: String) = SavedDevice(
    ip = ip,
    firstSeen = optLong("firstSeen"),
    lastSeen = optLong("lastSeen"),
    lastName = str("lastName"),
    kind = str("kind"),
    customName = str("customName"),
    notes = str("notes"),
    mac = str("mac"),
    tracked = optBoolean("tracked", false),
)
