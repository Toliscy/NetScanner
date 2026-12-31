package com.example.netscanner

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ConnectException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger

data class NetInfo(
    val address: Inet4Address,
    val prefix: Int,
    val gateway: String?,                 // IP του router
) {
    val ip: String get() = address.hostAddress!!

    /** Ανήκει αυτή η IP σε αυτό το δίκτυο; (π.χ. 192.168.0.5 δεν ανήκει στο 192.168.2.0/24) */
    fun contains(ip: String): Boolean {
        val parts = ip.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4) return false
        val value = parts.fold(0) { acc, p -> (acc shl 8) or (p and 0xFF) }
        return (value and netMask(prefix)) == networkBase(this, prefix)
    }
    /** Σταθερό αναγνωριστικό του δικτύου, για να κρατάμε χωριστό ιστορικό ανά δίκτυο. */
    val id: String get() = "${intToIp(networkBase(this, prefix))}/$prefix@${gateway ?: "-"}"
}

data class Host(
    val ip: String,
    val dnsName: String? = null,          // από reverse DNS
    val mdnsName: String? = null,         // από mDNS (πιο φιλικό, π.χ. "Living Room TV")
    val latencyMs: Long? = null,          // null = βρέθηκε μόνο μέσω mDNS
    val services: List<String> = emptyList(),
    val netbiosName: String? = null,      // όνομα υπολογιστή Windows
    val mac: String? = null,              // αν βρέθηκε (NetBIOS, mDNS, router)
)

data class PortResult(val port: Int, val service: String)

sealed interface ScanEvent {
    data class Found(val host: Host) : ScanEvent
    data class Progress(val done: Int, val total: Int) : ScanEvent
}

object Scanner {

    /** Θύρες που δοκιμάζουμε για να καταλάβουμε αν μια συσκευή είναι "ζωντανή". */
    private val PROBE_PORTS = intArrayOf(80, 443, 22, 445, 139, 53, 8080, 62078, 7000, 9100)

    /** Συνηθισμένες θύρες για τον έλεγχο μιας συσκευής. */
    val COMMON_PORTS = linkedMapOf(
        21 to "FTP", 22 to "SSH", 23 to "Telnet", 25 to "SMTP", 53 to "DNS",
        80 to "HTTP", 110 to "POP3", 139 to "NetBIOS", 143 to "IMAP", 443 to "HTTPS",
        445 to "SMB", 554 to "RTSP (κάμερα)", 631 to "IPP (εκτυπωτής)", 1883 to "MQTT",
        3306 to "MySQL", 3389 to "RDP", 5000 to "UPnP/HTTP", 5900 to "VNC",
        7000 to "AirPlay", 8000 to "HTTP-alt", 8080 to "HTTP-proxy", 8443 to "HTTPS-alt",
        9100 to "Εκτυπωτής", 32400 to "Plex", 62078 to "iPhone sync"
    )

    /** Επιστρέφει τα στοιχεία του Wi‑Fi/Ethernet που είμαστε συνδεδεμένοι, ή null. */
    fun currentNetwork(context: Context): NetInfo? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val network = cm.activeNetwork ?: return null
        val caps = cm.getNetworkCapabilities(network) ?: return null
        val isLan = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        if (!isLan) return null
        val props = cm.getLinkProperties(network) ?: return null
        val link = props.linkAddresses.firstOrNull { it.address is Inet4Address } ?: return null
        val gateway = props.routes
            .firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
            ?.gateway?.hostAddress
        return NetInfo(link.address as Inet4Address, link.prefixLength, gateway)
    }

    /** Όλες οι διευθύνσεις του subnet (μέχρι /24, δηλαδή 254 hosts), χωρίς τη δική μας. */
    fun hostsOf(net: NetInfo): List<InetAddress> {
        val prefix = net.prefix.coerceIn(24, 30)
        val own = ipToInt(net.address)
        val base = networkBase(net, prefix)
        val count = (1 shl (32 - prefix)) - 2
        return (1..count)
            .map { base + it }
            .filter { it != own }
            .map { InetAddress.getByAddress(ByteBuffer.allocate(4).putInt(it).array()) }
    }

    /** Η διεύθυνση broadcast του δικτύου (π.χ. 192.168.1.255), για το Wake‑on‑LAN. */
    fun broadcastOf(net: NetInfo): InetAddress {
        val prefix = net.prefix.coerceIn(0, 32)
        val mask = if (prefix == 0) 0 else (-1 shl (32 - prefix))
        val bcast = (ipToInt(net.address) and mask) or mask.inv()
        return InetAddress.getByAddress(ByteBuffer.allocate(4).putInt(bcast).array())
    }

    /** Ελέγχει αν υπάρχει συσκευή σε αυτή τη διεύθυνση. Επιστρέφει latency σε ms ή null. */
    fun probe(addr: InetAddress, timeoutMs: Int): Long? {
        val start = System.nanoTime()
        fun elapsed() = (System.nanoTime() - start) / 1_000_000

        try {
            if (addr.isReachable(timeoutMs)) return elapsed()
        } catch (_: IOException) { }

        for (port in PROBE_PORTS) {
            try {
                Socket().use { it.connect(InetSocketAddress(addr, port), timeoutMs) }
                return elapsed()                       // θύρα ανοιχτή → συσκευή υπάρχει
            } catch (e: ConnectException) {
                // "Connection refused" σημαίνει ότι η συσκευή απάντησε, άρα υπάρχει
                if (e.message?.contains("ECONNREFUSED") == true) return elapsed()
            } catch (_: IOException) { }
        }
        return null
    }

    /**
     * "Ζέσταμα" πριν τη σάρωση: στέλνει ένα μικρό πακέτο UDP σε κάθε διεύθυνση, δύο φορές.
     * Έτσι το κινητό μαθαίνει (μέσω ARP) πού βρίσκεται κάθε συσκευή και οι συσκευές σε
     * εξοικονόμηση ενέργειας "ξυπνούν". Χωρίς αυτό, η πρώτη σάρωση έχανε συσκευές.
     */
    private suspend fun warmUp(hosts: List<InetAddress>) = withContext(Dispatchers.IO) {
        val payload = byteArrayOf(0)
        runCatching {
            DatagramSocket().use { socket ->
                repeat(2) { round ->
                    hosts.forEach { addr ->
                        runCatching { socket.send(DatagramPacket(payload, payload.size, addr, 9)) }
                    }
                    if (round == 0) delay(400)
                }
            }
        }
        delay(1_200)                                    // χρόνος για τις απαντήσεις ARP
    }

    /** Σαρώνει όλο το subnet παράλληλα και στέλνει αποτελέσματα όπως βρίσκονται. */
    fun scan(net: NetInfo, parallelism: Int = 96, timeoutMs: Int = 400): Flow<ScanEvent> = channelFlow {
        val hosts = hostsOf(net)
        send(ScanEvent.Progress(0, hosts.size))
        warmUp(hosts)
        val semaphore = Semaphore(parallelism)
        val done = AtomicInteger()
        // Το channelFlow ολοκληρώνεται αυτόματα όταν τελειώσουν όλα τα launch.
        hosts.forEach { addr ->
            launch(Dispatchers.IO) {
                semaphore.withPermit {
                    probe(addr, timeoutMs)?.let { ms ->
                        val name = runCatching { addr.canonicalHostName }.getOrNull()
                            ?.takeIf { it != addr.hostAddress }
                        val nb = NetBios.query(addr)
                        send(ScanEvent.Found(Host(
                            ip = addr.hostAddress!!, dnsName = name, latencyMs = ms,
                            netbiosName = nb?.name, mac = nb?.mac,
                        )))
                    }
                    send(ScanEvent.Progress(done.incrementAndGet(), hosts.size))
                }
            }
        }
    }

    /** Ελέγχει τις συνηθισμένες θύρες μιας συσκευής. */
    suspend fun scanPorts(ip: String, timeoutMs: Int = 500): List<PortResult> = coroutineScope {
        val addr = InetAddress.getByName(ip)
        COMMON_PORTS.map { (port, service) ->
            async(Dispatchers.IO) {
                try {
                    Socket().use { it.connect(InetSocketAddress(addr, port), timeoutMs) }
                    PortResult(port, service)
                } catch (_: IOException) {
                    null
                }
            }
        }.awaitAll().filterNotNull()
    }

    /** "Ping" μιας συσκευής: στέλνει [count] δοκιμές και επιστρέφει τον χρόνο της καθεμιάς (null = χωρίς απάντηση). */
    fun ping(ip: String, count: Int = 4, timeoutMs: Int = 1_000): Flow<Long?> = flow {
        val addr = withContext(Dispatchers.IO) { InetAddress.getByName(ip) }
        repeat(count) { i ->
            emit(withContext(Dispatchers.IO) { probe(addr, timeoutMs) })
            if (i < count - 1) delay(400)
        }
    }
}

private fun ipToInt(addr: InetAddress): Int = ByteBuffer.wrap(addr.address).int

private fun intToIp(value: Int): String =
    InetAddress.getByAddress(ByteBuffer.allocate(4).putInt(value).array()).hostAddress!!

private fun netMask(prefix: Int): Int = if (prefix <= 0) 0 else (-1 shl (32 - prefix.coerceAtMost(32)))

private fun networkBase(net: NetInfo, prefix: Int): Int = ipToInt(net.address) and netMask(prefix)

/** Για ταξινόμηση IP αριθμητικά (192.168.1.2 πριν το 192.168.1.10). */
fun ipSortKey(ip: String): Long = ip.split('.').fold(0L) { acc, part -> acc * 256 + (part.toLongOrNull() ?: 0) }
