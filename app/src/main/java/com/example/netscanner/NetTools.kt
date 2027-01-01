package com.example.netscanner

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

/** Εργαλεία που χρειάζονται ίντερνετ ή ειδικά πακέτα: δημόσια IP, Wake‑on‑LAN. */
object NetTools {

    private val MAC_REGEX = Regex("^([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}$")

    fun isValidMac(mac: String) = MAC_REGEX.matches(mac.trim())

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", "NetScanner/1.6 (Android)")
        }

    /** Η δημόσια IP σου, όπως τη βλέπει το ίντερνετ. */
    suspend fun publicIp(): String = withContext(Dispatchers.IO) {
        val conn = open("https://api.ipify.org")
        try {
            conn.inputStream.bufferedReader().use { it.readText().trim() }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Στέλνει "magic packet" Wake‑on‑LAN για να ξυπνήσει έναν υπολογιστή.
     * Ο υπολογιστής πρέπει να έχει ενεργό το Wake‑on‑LAN στις ρυθμίσεις του.
     */
    suspend fun wakeOnLan(mac: String, broadcast: InetAddress) = withContext(Dispatchers.IO) {
        require(isValidMac(mac)) { "Μη έγκυρη διεύθυνση MAC" }
        val macBytes = mac.trim().split(':', '-').map { it.toInt(16).toByte() }
        val packet = ByteArray(6) { 0xFF.toByte() } + List(16) { macBytes }.flatten().toByteArray()
        val targets = listOf(broadcast, InetAddress.getByName("255.255.255.255"))
        DatagramSocket().use { socket ->
            socket.broadcast = true
            for (target in targets) for (port in intArrayOf(9, 7)) {
                socket.send(DatagramPacket(packet, packet.size, target, port))
            }
        }
    }
}
