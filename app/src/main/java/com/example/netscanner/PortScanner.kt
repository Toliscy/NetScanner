package com.example.netscanner

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

enum class PortStatus { OPEN, CLOSED, FILTERED }

/** Σαρωτής θυρών TCP για οποιαδήποτε διεύθυνση (τοπική ή στο ίντερνετ). */
object PortScanner {

    const val MAX_PORTS = 10_000

    /** Ονόματα υπηρεσιών πέρα από τις βασικές του [Scanner.COMMON_PORTS]. */
    private val EXTRA = mapOf(
        465 to "SMTPS", 587 to "SMTP (αποστολή)", 993 to "IMAPS", 995 to "POP3S",
        1194 to "OpenVPN", 1880 to "Node-RED", 2049 to "NFS", 3000 to "Web app / Grafana",
        5432 to "PostgreSQL", 5601 to "Kibana", 6379 to "Redis", 8086 to "InfluxDB",
        8096 to "Jellyfin", 8123 to "Home Assistant", 8554 to "RTSP (κάμερα)", 8888 to "HTTP-alt",
        9000 to "Portainer / HTTP", 9090 to "Prometheus / Cockpit", 9443 to "HTTPS-alt",
        10000 to "Webmin", 27017 to "MongoDB", 37777 to "Κάμερα Dahua", 51413 to "Torrent",
    )

    /** Θύρες που συνήθως έχουν σελίδα web (για κουμπί «Άνοιγμα»). */
    private val HTTPS_PORTS = setOf(443, 8443, 9443)
    private val WEB_PORTS = setOf(80, 443, 3000, 5000, 8000, 8080, 8096, 8123, 8443, 8888, 9000, 9090, 9443, 10000, 32400)

    val COMMON: List<Int> = (Scanner.COMMON_PORTS.keys + EXTRA.keys).sorted()

    fun serviceName(port: Int): String = Scanner.COMMON_PORTS[port] ?: EXTRA[port] ?: ""

    fun webUrl(host: String, port: Int): String? {
        if (port !in WEB_PORTS) return null
        val scheme = if (port in HTTPS_PORTS) "https" else "http"
        val default = (scheme == "http" && port == 80) || (scheme == "https" && port == 443)
        return if (default) "$scheme://$host" else "$scheme://$host:$port"
    }

    /** "80, 443, 8000-8100" → λίστα θυρών. null αν δεν είναι έγκυρο ή είναι πάνω από [MAX_PORTS]. */
    fun parse(spec: String): List<Int>? {
        val ports = sortedSetOf<Int>()
        val tokens = spec.split(',', ' ', ';').map { it.trim() }.filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        for (t in tokens) {
            val range = t.split('-', '–').map { it.trim() }
            when (range.size) {
                1 -> ports += range[0].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
                2 -> {
                    val a = range[0].toIntOrNull() ?: return null
                    val b = range[1].toIntOrNull() ?: return null
                    if (a !in 1..65535 || b !in 1..65535 || a > b || b - a >= MAX_PORTS) return null
                    ports += a..b
                }
                else -> return null
            }
            if (ports.size > MAX_PORTS) return null
        }
        return ports.toList()
    }

    suspend fun resolve(host: String): InetAddress = withContext(Dispatchers.IO) {
        val all = InetAddress.getAllByName(host.trim())
        all.firstOrNull { it is Inet4Address } ?: all.first()
    }

    fun isPrivate(addr: InetAddress) = addr.isSiteLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress

    /** Ελέγχει τις θύρες παράλληλα και στέλνει το αποτέλεσμα κάθε θύρας μόλις βγει. */
    fun scan(addr: InetAddress, ports: List<Int>, timeoutMs: Int = 1_000, parallelism: Int = 200): Flow<Pair<Int, PortStatus>> =
        channelFlow {
            val semaphore = Semaphore(parallelism)
            ports.forEach { port ->
                launch(Dispatchers.IO) {
                    semaphore.withPermit {
                        val status = try {
                            Socket().use { it.connect(InetSocketAddress(addr, port), timeoutMs) }
                            PortStatus.OPEN
                        } catch (e: ConnectException) {
                            // "refused" = η συσκευή απάντησε ότι η θύρα είναι κλειστή· αλλιώς τείχος προστασίας
                            if (e.message?.contains("ECONNREFUSED") == true) PortStatus.CLOSED else PortStatus.FILTERED
                        } catch (_: IOException) {
                            PortStatus.FILTERED
                        }
                        send(port to status)
                    }
                }
            }
        }
}
