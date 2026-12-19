package com.example.netscanner

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

/** Εργαλεία που χρειάζονται ίντερνετ ή ειδικά πακέτα: δημόσια IP, τεστ ταχύτητας, Wake‑on‑LAN. */
object NetTools {

    private const val DOWN_URL = "https://speed.cloudflare.com/__down?bytes="
    private const val UP_URL = "https://speed.cloudflare.com/__up"
    private const val DOWN_BYTES = 50_000_000L          // μέγιστο· σταματάμε νωρίτερα στα ~8 δευτ.
    private const val MAX_TEST_NS = 8_000_000_000L

    private val MAC_REGEX = Regex("^([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}$")

    fun isValidMac(mac: String) = MAC_REGEX.matches(mac.trim())

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", "NetScanner/1.1 (Android)")
        }

    private fun mbps(bytes: Long, nanos: Long): Double =
        if (nanos <= 0) 0.0 else bytes * 8.0 / (nanos / 1e9) / 1e6

    /** Η δημόσια IP σου, όπως τη βλέπει το ίντερνετ. */
    suspend fun publicIp(): String = withContext(Dispatchers.IO) {
        val conn = open("https://api.ipify.org")
        try {
            conn.inputStream.bufferedReader().use { it.readText().trim() }
        } finally {
            conn.disconnect()
        }
    }

    /** Καθυστέρηση (ms) προς τον server του τεστ: η καλύτερη από μερικές δοκιμές. */
    suspend fun latency(): Long = withContext(Dispatchers.IO) {
        val times = (1..6).map {
            ensureActive()
            val t0 = System.nanoTime()
            val conn = open(DOWN_URL + "0")
            conn.inputStream.use { it.readBytes() }   // χωρίς disconnect: η σύνδεση ξαναχρησιμοποιείται
            (System.nanoTime() - t0) / 1_000_000
        }
        times.drop(1).min()                            // η πρώτη περιλαμβάνει το "χειραψία" TLS
    }

    /** Ταχύτητα λήψης σε Mbps. Το [onProgress] δέχεται την τρέχουσα ταχύτητα. */
    suspend fun download(onProgress: (Double) -> Unit): Double = withContext(Dispatchers.IO) {
        val conn = open(DOWN_URL + DOWN_BYTES)
        try {
            conn.inputStream.use { input ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                val start = System.nanoTime()
                var lastReport = start
                while (true) {
                    ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    val now = System.nanoTime()
                    if (now - lastReport > 250_000_000) {
                        onProgress(mbps(total, now - start)); lastReport = now
                    }
                    if (now - start > MAX_TEST_NS) break
                }
                mbps(total, System.nanoTime() - start)
            }
        } finally {
            conn.disconnect()
        }
    }

    /** Ταχύτητα αποστολής σε Mbps. Στέλνει [bytes] δεδομένα. */
    suspend fun upload(bytes: Long, onProgress: (Double) -> Unit): Double = withContext(Dispatchers.IO) {
        val conn = open(UP_URL).apply {
            requestMethod = "POST"
            doOutput = true
            setFixedLengthStreamingMode(bytes)
            setRequestProperty("Content-Type", "application/octet-stream")
        }
        try {
            val chunk = ByteArray(64 * 1024)
            var sent = 0L
            val start = System.nanoTime()
            var lastReport = start
            conn.outputStream.use { out ->
                while (sent < bytes) {
                    ensureActive()
                    val n = minOf(chunk.size.toLong(), bytes - sent).toInt()
                    out.write(chunk, 0, n)
                    sent += n
                    val now = System.nanoTime()
                    if (now - lastReport > 250_000_000) {
                        onProgress(mbps(sent, now - start)); lastReport = now
                    }
                }
            }
            conn.responseCode                          // περιμένουμε να τα παραλάβει ο server
            mbps(sent, System.nanoTime() - start)
        } finally {
            conn.disconnect()
        }
    }

    /** Πόσα δεδομένα να στείλουμε στο τεστ αποστολής: περίπου 4 δευτ. με την ταχύτητα λήψης. */
    fun uploadSizeFor(downMbps: Double): Long =
        (downMbps * 125_000 * 4).toLong().coerceIn(1_000_000L, 25_000_000L)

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
