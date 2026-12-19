package com.example.netscanner

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Ερώτημα NetBIOS "node status" (UDP 137). Το απαντούν οι υπολογιστές Windows
 * (και όσοι τρέχουν Samba) με το όνομά τους και τη MAC της κάρτας δικτύου.
 */
object NetBios {

    data class Info(val name: String?, val mac: String?)

    private val QUERY: ByteArray = ByteArrayOutputStream().apply {
        intArrayOf(0x13, 0x37, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0).forEach { write(it) }   // κεφαλίδα
        write(0x20)                                                                  // όνομα "*" κωδικοποιημένο
        val name = ByteArray(16).also { it[0] = '*'.code.toByte() }
        for (b in name) {
            val v = b.toInt() and 0xFF
            write('A'.code + (v shr 4)); write('A'.code + (v and 0x0F))
        }
        write(0)
        intArrayOf(0, 0x21, 0, 1).forEach { write(it) }                             // τύπος NBSTAT, κλάση IN
    }.toByteArray()

    fun query(addr: InetAddress, timeoutMs: Int = 700): Info? = try {
        DatagramSocket().use { socket ->
            socket.soTimeout = timeoutMs
            socket.send(DatagramPacket(QUERY, QUERY.size, addr, 137))
            val buf = ByteArray(2048)
            val packet = DatagramPacket(buf, buf.size)
            socket.receive(packet)
            runCatching { parse(buf, packet.length) }.getOrNull()
        }
    } catch (_: IOException) {
        null
    }

    private fun parse(d: ByteArray, len: Int): Info? {
        var o = 12
        if (o >= len) return null
        // παράλειψη του ονόματος της απάντησης
        if ((d[o].toInt() and 0xC0) == 0xC0) o += 2
        else {
            while (o < len && d[o].toInt() != 0) o += (d[o].toInt() and 0xFF) + 1
            o += 1
        }
        o += 2 + 2 + 4 + 2                                  // τύπος, κλάση, TTL, μήκος
        if (o >= len) return null
        val count = d[o].toInt() and 0xFF
        o += 1

        var name: String? = null
        for (i in 0 until count) {
            val base = o + i * 18
            if (base + 18 > len) return null
            val suffix = d[base + 15].toInt() and 0xFF
            val isGroup = (d[base + 16].toInt() and 0x80) != 0
            if (name == null && suffix == 0x00 && !isGroup) {
                name = String(d, base, 15, Charsets.US_ASCII).trim().takeIf { it.isNotEmpty() }
            }
        }
        val macOff = o + count * 18
        val mac = if (macOff + 6 <= len) {
            (0 until 6).joinToString(":") { "%02X".format(d[macOff + it]) }
                .takeIf { it != "00:00:00:00:00:00" }
        } else null
        return Info(name, mac)
    }
}

/** Κατασκευαστές καρτών δικτύου από τα πρώτα 3 bytes της MAC (λίστα που μπαίνει στο APK κατά το build). */
object VendorDb {

    @Volatile private var map: Map<String, String> = emptyMap()

    fun load(context: Context) {
        if (map.isNotEmpty()) return
        map = runCatching {
            context.assets.open("oui.txt").bufferedReader().useLines { lines ->
                lines.mapNotNull { line ->
                    val tab = line.indexOf('\t')
                    if (tab == 6) line.substring(0, 6) to line.substring(7) else null
                }.toMap(HashMap())
            }
        }.getOrDefault(emptyMap())
    }

    /** Οι "ιδιωτικές" MAC (π.χ. κινητών) είναι τυχαίες και δεν αντιστοιχούν σε κατασκευαστή. */
    fun isRandom(mac: String): Boolean =
        runCatching { (mac.substring(0, 2).toInt(16) and 0x02) != 0 }.getOrDefault(false)

    fun vendorOf(mac: String): String? =
        map[mac.replace(":", "").replace("-", "").uppercase().take(6)]

    /** Κείμενο για εμφάνιση: κατασκευαστής, ή ότι η MAC είναι τυχαία. */
    fun describe(mac: String): String? =
        if (isRandom(mac)) "Ιδιωτική (τυχαία) MAC" else vendorOf(mac)
}

/** Η MAC του Wi‑Fi του router (BSSID). Χρειάζεται άδεια ακριβούς τοποθεσίας και ανοιχτή Τοποθεσία. */
@Suppress("DEPRECATION")
fun readRouterMac(context: Context): String? {
    val granted = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
    if (!granted) return null
    val wifi = context.applicationContext.getSystemService(WifiManager::class.java) ?: return null
    val bssid = wifi.connectionInfo?.bssid?.uppercase() ?: return null
    return bssid.takeIf { NetTools.isValidMac(it) && it != "02:00:00:00:00:00" }
}

fun hasLocationPermission(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
