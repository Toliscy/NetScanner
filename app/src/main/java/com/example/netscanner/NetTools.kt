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
import java.util.concurrent.atomic.AtomicReference

/** Ο server απάντησε με κωδικό σφάλματος (π.χ. 429 = πάρα πολλά αιτήματα). */
class HttpStatusException(val code: Int) : IOException("HTTP $code")

/** Εργαλεία που χρειάζονται ίντερνετ ή ειδικά πακέτα: δημόσια IP, τεστ ταχύτητας, Wake‑on‑LAN. */
object NetTools {

    private const val DOWN_URL = "https://speed.cloudflare.com/__down?bytes="
    private const val UP_URL = "https://speed.cloudflare.com/__up"

    // Ρυθμίσεις του τεστ ταχύτητας
    private const val STREAMS = 4                         // παράλληλες συνδέσεις· με 8 η Cloudflare απέρριπτε τα αιτήματα
    private const val TEST_NS = 10_000_000_000L           // διάρκεια κάθε μέτρησης: 10 δευτ.
    private const val WARMUP_NS = 2_500_000_000L          // τα πρώτα 2,5 δευτ. δεν μετράνε (η σύνδεση "ανεβάζει στροφές")
    private const val SAMPLE_MS = 250L
    private const val DOWN_REQUEST_BYTES = 25_000_000L
    private const val UP_REQUEST_BYTES = 10_000_000L     // μεγαλύτερα αιτήματα = λιγότερες παύσεις ανάμεσά τους

    private val MAC_REGEX = Regex("^([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}$")

    fun isValidMac(mac: String) = MAC_REGEX.matches(mac.trim())

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", "NetScanner/1.4 (Android)")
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
    /** Κωδικοί αεροδρομίων (έτσι ονομάζει η Cloudflare τα κέντρα της) → πόλη. */
    private val COLO_CITIES = mapOf(
        "LCA" to "Λάρνακα", "ATH" to "Αθήνα", "SKG" to "Θεσσαλονίκη", "IST" to "Κωνσταντινούπολη",
        "SOF" to "Σόφια", "OTP" to "Βουκουρέστι", "BUD" to "Βουδαπέστη", "VIE" to "Βιέννη",
        "FRA" to "Φρανκφούρτη", "MUC" to "Μόναχο", "MXP" to "Μιλάνο", "FCO" to "Ρώμη",
        "MRS" to "Μασσαλία", "CDG" to "Παρίσι", "AMS" to "Άμστερνταμ", "LHR" to "Λονδίνο",
        "MAD" to "Μαδρίτη", "TLV" to "Τελ Αβίβ", "AMM" to "Αμμάν", "BEY" to "Βηρυτός",
        "CAI" to "Κάιρο", "DXB" to "Ντουμπάι", "WAW" to "Βαρσοβία", "PRG" to "Πράγα",
    )

    /** Σε ποιο κέντρο της Cloudflare γίνεται το τεστ, π.χ. "Cloudflare · Αθήνα (ATH)". */
    suspend fun serverName(): String? = withContext(Dispatchers.IO) {
        runCatching {
            val conn = open("https://speed.cloudflare.com/meta")
            val json = try {
                conn.inputStream.bufferedReader().use { it.readText() }
            } finally {
                conn.disconnect()
            }
            val colo = org.json.JSONObject(json).optString("colo").takeIf { it.isNotBlank() } ?: return@runCatching null
            val city = COLO_CITIES[colo.uppercase()]
            "Cloudflare · " + (city?.let { "$it ($colo)" } ?: colo)
        }.getOrNull()
    }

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

        val lastError = AtomicReference<IOException?>(null)

        val jobs = List(STREAMS) { i ->
            launch(Dispatchers.IO) {
                delay(i * 150L)                       // όχι όλες μαζί, για να μην τις "κόψει" ο server
                val scope: CoroutineScope = this
                val stop = { System.nanoTime() > deadline || !scope.isActive }
                var failures = 0
                while (!stop() && failures < 4) {
                    try {
                        worker(stop, counter)
                    } catch (e: HttpStatusException) {
                        lastError.set(e)
                        if (e.code == 429 || e.code == 403) break   // ο server είπε "φτάνει": δεν επιμένουμε
                        failures++
                        delay(500)
                    } catch (e: IOException) {
                        if (stop()) break                 // κόπηκε επειδή τελείωσε ο χρόνος: φυσιολογικό
                        lastError.set(e)
                        failures++
                        delay(500)                        // μικρή παύση και ξαναδοκιμάζει
                    }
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

        if (samples.size < 4 || counter.get() == 0L) throw IOException(explain(lastError.get()))
        stableAverage(samples)
    }

    /** Κατανοητή εξήγηση για το γιατί απέτυχε μια μέτρηση. */
    private fun explain(e: IOException?): String = when {
        e is HttpStatusException && e.code == 429 ->
            "η Cloudflare περιόρισε προσωρινά τα τεστ (πολλά αιτήματα). Δοκίμασε ξανά σε λίγα λεπτά"
        e is HttpStatusException -> "ο server απάντησε με σφάλμα ${e.code}"
        e is java.net.UnknownHostException -> "δεν βρέθηκε ο server (πρόβλημα DNS ή χωρίς ίντερνετ)"
        e is java.net.SocketTimeoutException -> "ο server δεν απάντησε εγκαίρως"
        e != null -> "σφάλμα σύνδεσης: ${e.message ?: e.javaClass.simpleName}"
        else -> "δεν ήρθαν δεδομένα από τον server"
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
                val code = conn.responseCode
                if (code != 200) throw HttpStatusException(code)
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
                val code = conn.responseCode           // ο server τα παρέλαβε
                if (code >= 400) throw HttpStatusException(code)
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
