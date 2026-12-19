package com.example.netscanner

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.util.concurrent.atomic.AtomicLong

/** Εργαλεία που χρειάζονται ίντερνετ ή ειδικά πακέτα: δημόσια IP, τεστ ταχύτητας, Wake‑on‑LAN. */
object NetTools {

    private const val DOWN_URL = "https://speed.cloudflare.com/__down?bytes="
    private const val UP_URL = "https://speed.cloudflare.com/__up"

    // Ρυθμίσεις του τεστ ταχύτητας
    private const val STREAMS = 4                         // παράλληλες συνδέσεις, όπως τα κανονικά speed tests
    private const val TEST_NS = 10_000_000_000L           // διάρκεια κάθε μέτρησης: 10 δευτ.
    private const val WARMUP_NS = 2_500_000_000L          // τα πρώτα 2,5 δευτ. δεν μετράνε (η σύνδεση "ανεβάζει στροφές")
    private const val SAMPLE_MS = 250L
    private const val DOWN_REQUEST_BYTES = 25_000_000L
    private const val UP_REQUEST_BYTES = 4_000_000L

    private val MAC_REGEX = Regex("^([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}$")

    fun isValidMac(mac: String) = MAC_REGEX.matches(mac.trim())

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", "NetScanner/1.3 (Android)")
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

    /** Καθυστέρηση (ms) προς τον server του τεστ: η διάμεσος από 10 δοκιμές. */
    suspend fun latency(): Long = withContext(Dispatchers.IO) {
        val times = (1..11).map {
            ensureActive()
            val t0 = System.nanoTime()
            val conn = open(DOWN_URL + "0")
            conn.inputStream.use { it.readBytes() }   // χωρίς disconnect: η σύνδεση ξαναχρησιμοποιείται
            (System.nanoTime() - t0) / 1_000_000
        }
        times.drop(1).sorted()[5]                     // η πρώτη περιλαμβάνει τη "χειραψία" TLS
    }

    /**
     * Τρέχει [STREAMS] παράλληλες μεταφορές για [TEST_NS], παίρνει δείγμα κάθε [SAMPLE_MS]
     * και επιστρέφει έναν σταθερό μέσο όρο (χωρίς το ζέσταμα και τις ακραίες τιμές).
     */
    private suspend fun measure(
        onProgress: (Double) -> Unit,
        worker: (stop: () -> Boolean, counter: AtomicLong) -> Unit,
    ): Double = coroutineScope {
        val counter = AtomicLong()
        val start = System.nanoTime()
        val deadline = start + TEST_NS

        val jobs = List(STREAMS) {
            launch(Dispatchers.IO) {
                val scope: CoroutineScope = this
                try {
                    worker({ System.nanoTime() > deadline || !scope.isActive }, counter)
                } catch (_: IOException) {
                    // μία σύνδεση απέτυχε ή κόπηκε στο τέλος· οι υπόλοιπες συνεχίζουν
                }
            }
        }

        val samples = mutableListOf<Double>()
        val recent = ArrayDeque<Pair<Long, Long>>()   // (χρόνος, bytes) για ζωντανή ένδειξη ~1 δευτ.
        var prevT = start
        var prevBytes = 0L
        while (System.nanoTime() < deadline && jobs.any { it.isActive }) {
            delay(SAMPLE_MS)
            val now = System.nanoTime()
            val bytes = counter.get()
            if (now - start > WARMUP_NS) samples += mbps(bytes - prevBytes, now - prevT)
            recent.addLast(now to bytes)
            while (recent.size > 4) recent.removeFirst()
            val (t0, b0) = recent.first()
            if (now > t0) onProgress(mbps(bytes - b0, now - t0))
            prevT = now; prevBytes = bytes
        }
        jobs.forEach { it.cancel() }

        if (samples.size < 4) throw IOException("η σύνδεση διακόπηκε")
        stableAverage(samples)
    }

    /** Μέσος όρος των δειγμάτων από το 30ό έως το 90ό εκατοστημόριο (κόβει βυθίσματα και αιχμές). */
    private fun stableAverage(samples: List<Double>): Double {
        val sorted = samples.sorted()
        val from = (sorted.size * 0.3).toInt()
        val to = (sorted.size * 0.9).toInt().coerceIn(from + 1, sorted.size)
        return sorted.subList(from, to).average()
    }

    /** Ταχύτητα λήψης σε Mbps. Το [onProgress] δέχεται την τρέχουσα ταχύτητα. */
    suspend fun download(onProgress: (Double) -> Unit): Double = measure(onProgress) { stop, counter ->
        val buf = ByteArray(64 * 1024)
        while (!stop()) {
            val conn = open(DOWN_URL + DOWN_REQUEST_BYTES)
            try {
                conn.inputStream.use { input ->
                    while (!stop()) {
                        val n = input.read(buf)
                        if (n < 0) break
                        counter.addAndGet(n.toLong())
                    }
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    /** Ταχύτητα αποστολής σε Mbps. Το [onProgress] δέχεται την τρέχουσα ταχύτητα. */
    suspend fun upload(onProgress: (Double) -> Unit): Double = measure(onProgress) { stop, counter ->
        val chunk = ByteArray(64 * 1024)
        while (!stop()) {
            val conn = open(UP_URL).apply {
                requestMethod = "POST"
                doOutput = true
                setFixedLengthStreamingMode(UP_REQUEST_BYTES)
                setRequestProperty("Content-Type", "application/octet-stream")
            }
            try {
                conn.outputStream.use { out ->
                    var sent = 0L
                    while (sent < UP_REQUEST_BYTES) {
                        if (stop()) throw IOException("τέλος χρόνου")   // κόβει το αίτημα στη μέση
                        val n = minOf(chunk.size.toLong(), UP_REQUEST_BYTES - sent).toInt()
                        out.write(chunk, 0, n)
                        sent += n
                        counter.addAndGet(n.toLong())
                    }
                }
                conn.responseCode                      // ο server τα παρέλαβε
            } finally {
                conn.disconnect()
            }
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
