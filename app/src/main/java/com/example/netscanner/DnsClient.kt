package com.example.netscanner

import android.content.Context
import android.net.ConnectivityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import kotlin.random.Random

/** Απάντηση ενός DNS server. */
data class DnsServerResult(
    val server: String,
    val label: String,
    val ms: Long? = null,
    val addresses: List<String> = emptyList(),
    val ttl: Int? = null,               // δευτερόλεπτα που ισχύει η απάντηση
    val cname: String? = null,          // αν το όνομα είναι "ψευδώνυμο" άλλου
    val error: String? = null,
)

data class DnsResult(
    val query: String,
    val results: List<DnsServerResult>,
    val reverseName: String?,           // για αναζήτηση IP → όνομα
    val publicIp: String?,
) {
    val allAddresses: Set<String> get() = results.flatMap { it.addresses }.toSet()
    val pointsToPublicIp: Boolean? get() =
        if (publicIp == null || allAddresses.isEmpty()) null else publicIp in allAddresses
}

/**
 * Μικρός DNS client: στέλνει ερώτημα τύπου A κατευθείαν σε έναν server (UDP 53),
 * χωρίς τη μνήμη (cache) του Android, ώστε ο χρόνος να είναι ο πραγματικός.
 */
object DnsClient {

    fun queryA(name: String, server: String, label: String, timeoutMs: Int = 3_000): DnsServerResult {
        val id = Random.nextInt(0, 0xFFFF)
        val query = buildQuery(id, name)
        return try {
            DatagramSocket().use { socket ->
                socket.soTimeout = timeoutMs
                val start = System.nanoTime()
                socket.send(DatagramPacket(query, query.size, InetAddress.getByName(server), 53))
                val buf = ByteArray(1500)
                val packet = DatagramPacket(buf, buf.size)
                while (true) {
                    socket.receive(packet)
                    val gotId = ((buf[0].toInt() and 0xFF) shl 8) or (buf[1].toInt() and 0xFF)
                    if (gotId == id) break                       // αγνοεί άσχετα πακέτα
                }
                val ms = (System.nanoTime() - start) / 1_000_000
                parse(buf, packet.length, server, label, ms)
            }
        } catch (_: SocketTimeoutException) {
            DnsServerResult(server, label, error = "δεν απάντησε")
        } catch (e: IOException) {
            DnsServerResult(server, label, error = e.message ?: "σφάλμα δικτύου")
        }
    }

    private fun buildQuery(id: Int, name: String): ByteArray = ByteArrayOutputStream().apply {
        write(id shr 8); write(id and 0xFF)
        write(0x01); write(0x00)                                 // αναδρομική αναζήτηση
        write(0); write(1); repeat(6) { write(0) }               // 1 ερώτηση
        name.trimEnd('.').split('.').forEach { label ->
            val bytes = label.toByteArray(Charsets.UTF_8)
            write(bytes.size); write(bytes)
        }
        write(0)
        write(0); write(1)                                       // τύπος A
        write(0); write(1)                                       // κλάση IN
    }.toByteArray()

    private fun u16(d: ByteArray, o: Int) = ((d[o].toInt() and 0xFF) shl 8) or (d[o + 1].toInt() and 0xFF)

    private fun skipName(d: ByteArray, start: Int): Int {
        var o = start
        while (true) {
            val len = d[o].toInt() and 0xFF
            if (len == 0) return o + 1
            if (len and 0xC0 == 0xC0) return o + 2
            o += len + 1
        }
    }

    private fun readName(d: ByteArray, start: Int, len: Int): String {
        val parts = mutableListOf<String>()
        var o = start
        var jumps = 0
        while (o < len && jumps < 20) {
            val l = d[o].toInt() and 0xFF
            when {
                l == 0 -> break
                l and 0xC0 == 0xC0 -> { o = ((l and 0x3F) shl 8) or (d[o + 1].toInt() and 0xFF); jumps++ }
                else -> { parts += String(d, o + 1, l, Charsets.UTF_8); o += l + 1 }
            }
        }
        return parts.joinToString(".")
    }

    private fun parse(d: ByteArray, len: Int, server: String, label: String, ms: Long): DnsServerResult {
        return try {
            val rcode = d[3].toInt() and 0x0F
            if (rcode == 3) return DnsServerResult(server, label, ms, error = "το όνομα δεν υπάρχει")
            if (rcode != 0) return DnsServerResult(server, label, ms, error = "σφάλμα server ($rcode)")
            val qd = u16(d, 4)
            val an = u16(d, 6)
            var o = 12
            repeat(qd) { o = skipName(d, o) + 4 }
            val ips = mutableListOf<String>()
            var ttl: Int? = null
            var cname: String? = null
            repeat(an) {
                o = skipName(d, o)
                val type = u16(d, o)
                val recTtl = ((u16(d, o + 4).toLong() shl 16) or u16(d, o + 6).toLong()).toInt()
                val rdLen = u16(d, o + 8)
                val rd = o + 10
                when {
                    type == 1 && rdLen == 4 -> {
                        ips += (0 until 4).joinToString(".") { (d[rd + it].toInt() and 0xFF).toString() }
                        ttl = minOf(ttl ?: recTtl, recTtl)
                    }
                    type == 5 && cname == null -> cname = readName(d, rd, len)
                }
                o = rd + rdLen
            }
            if (ips.isEmpty()) DnsServerResult(server, label, ms, cname = cname, error = "χωρίς διεύθυνση IPv4")
            else DnsServerResult(server, label, ms, ips, ttl, cname)
        } catch (_: IndexOutOfBoundsException) {
            DnsServerResult(server, label, ms, error = "μη έγκυρη απάντηση")
        }
    }
}

private val IP_REGEX = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

/**
 * Αναζήτηση DNS: για όνομα ρωτάει παράλληλα τον DNS του δικτύου, την Google και την Cloudflare,
 * και ελέγχει αν το όνομα δείχνει στη δημόσια IP σου. Για IP βρίσκει το όνομα (αντίστροφη αναζήτηση).
 */
suspend fun dnsLookup(context: Context, query: String, knownPublicIp: String?): DnsResult = coroutineScope {
    val q = query.trim().trimEnd('.')
    if (IP_REGEX.matches(q)) {
        val name = withContext(Dispatchers.IO) {
            InetAddress.getByName(q).canonicalHostName.takeIf { it != q }
        }
        return@coroutineScope DnsResult(q, emptyList(), name ?: "δεν βρέθηκε όνομα", null)
    }

    val cm = context.getSystemService(ConnectivityManager::class.java)
    val networkDns = cm?.getLinkProperties(cm.activeNetwork)?.dnsServers
        ?.firstOrNull { it is Inet4Address }?.hostAddress
    val servers = listOfNotNull(
        networkDns?.let { it to "Δίκτυο (router)" },
        "8.8.8.8" to "Google",
        "1.1.1.1" to "Cloudflare",
    ).distinctBy { it.first }

    val publicIp = async { knownPublicIp ?: runCatching { NetTools.publicIp() }.getOrNull() }
    val results = servers.map { (ip, label) ->
        async(Dispatchers.IO) { DnsClient.queryA(q, ip, label) }
    }.awaitAll()

    DnsResult(q, results, null, publicIp.await())
}
