package com.example.netscanner

import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit

// ---------------- Traceroute ----------------

data class Hop(val ttl: Int, val ip: String?, val ms: Long?, val reached: Boolean)

object Traceroute {
    private val REPLY = Regex("""bytes from ([0-9.]+).*?time[=<]([0-9.]+)""")
    private val FROM = Regex("""[Ff]rom ([0-9.]+)""")

    /**
     * Βρίσκει τη διαδρομή μέχρι έναν server: στέλνει ping με TTL 1, 2, 3… και κοιτάζει ποιος
     * router απαντά "χρόνος ζωής έληξε" σε κάθε βήμα. Χρησιμοποιεί το ping του Android.
     */
    fun run(host: String, maxHops: Int = 30): Flow<Hop> = flow {
        val target = withContext(Dispatchers.IO) {
            InetAddress.getAllByName(host).firstOrNull { it is Inet4Address }
                ?: throw IllegalArgumentException("Δεν βρέθηκε διεύθυνση IPv4")
        }
        for (ttl in 1..maxHops) {
            val hop = withContext(Dispatchers.IO) { probe(target.hostAddress!!, ttl) }
            emit(hop)
            if (hop.reached) break
        }
    }

    private fun probe(ip: String, ttl: Int): Hop {
        val start = System.nanoTime()
        val proc = ProcessBuilder("/system/bin/ping", "-c", "1", "-n", "-t", ttl.toString(), "-W", "2", ip)
            .redirectErrorStream(true)
            .start()
        val out = proc.inputStream.bufferedReader().use { it.readText() }
        if (!proc.waitFor(5, TimeUnit.SECONDS)) proc.destroy()
        val elapsed = (System.nanoTime() - start) / 1_000_000

        REPLY.find(out)?.let { m ->
            return Hop(ttl, m.groupValues[1], m.groupValues[2].toDoubleOrNull()?.toLong() ?: elapsed, reached = true)
        }
        val from = FROM.find(out)?.groupValues?.get(1)
        return Hop(ttl, from, if (from != null) elapsed else null, reached = false)
    }
}

// ---------------- DNS ----------------

data class DnsResult(
    val query: String,
    val addresses: List<String>,
    val ms: Long,
    val reverseName: String?,
    val servers: List<String>,
)

suspend fun dnsLookup(context: Context, query: String): DnsResult = withContext(Dispatchers.IO) {
    val q = query.trim()
    val isIp = Regex("""^\d{1,3}(\.\d{1,3}){3}$""").matches(q)
    val start = System.nanoTime()
    val addrs = InetAddress.getAllByName(q)
    val ms = (System.nanoTime() - start) / 1_000_000
    val reverse = if (isIp) addrs.firstOrNull()?.canonicalHostName?.takeIf { it != q } else null
    val cm = context.getSystemService(ConnectivityManager::class.java)
    val servers = cm?.getLinkProperties(cm.activeNetwork)?.dnsServers?.mapNotNull { it.hostAddress }.orEmpty()
    DnsResult(q, addrs.mapNotNull { it.hostAddress }.distinct(), ms, reverse, servers)
}

// ---------------- Σήμα Wi‑Fi ----------------

data class WifiSignal(
    val rssi: Int,              // dBm
    val linkMbps: Int,
    val frequencyMhz: Int,
    val ssid: String?,          // χρειάζεται άδεια τοποθεσίας
) {
    val quality: Int get() = ((rssi + 100) * 2).coerceIn(0, 100)

    val label: String get() = when {
        rssi >= -55 -> "Εξαιρετικό"
        rssi >= -67 -> "Καλό"
        rssi >= -75 -> "Μέτριο"
        rssi >= -85 -> "Αδύναμο"
        else -> "Πολύ αδύναμο"
    }

    val band: String get() = when (frequencyMhz) {
        in 2400..2500 -> "2,4 GHz"
        in 4900..5900 -> "5 GHz"
        in 5925..7125 -> "6 GHz"
        else -> "—"
    }

    val channel: Int? get() = when (frequencyMhz) {
        2484 -> 14
        in 2412..2472 -> (frequencyMhz - 2407) / 5
        in 4900..5900 -> (frequencyMhz - 5000) / 5
        in 5955..7115 -> (frequencyMhz - 5950) / 5
        else -> null
    }
}

@Suppress("DEPRECATION")
fun readWifiSignal(context: Context): WifiSignal? {
    val wm = context.applicationContext.getSystemService(WifiManager::class.java) ?: return null
    val info = wm.connectionInfo ?: return null
    if (info.rssi <= -127 || info.networkId == -1 && info.rssi == 0) return null
    val ssid = info.ssid?.removeSurrounding("\"")?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
    return WifiSignal(info.rssi, info.linkSpeed, info.frequency, ssid)
}
