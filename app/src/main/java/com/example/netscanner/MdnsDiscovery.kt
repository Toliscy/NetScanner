package com.example.netscanner

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/** Μια υπηρεσία που ανακοινώνει μια συσκευή μέσω mDNS/Bonjour. */
data class MdnsService(val ip: String, val name: String, val label: String, val mac: String? = null)

object MdnsDiscovery {

    /** Τύποι υπηρεσιών που ψάχνουμε → φιλική ετικέτα. */
    private val SERVICE_TYPES = linkedMapOf(
        "_googlecast._tcp." to "Chromecast",
        "_androidtvremote2._tcp." to "Android TV",
        "_airplay._tcp." to "AirPlay",
        "_raop._tcp." to "AirPlay ήχος",
        "_companion-link._tcp." to "Apple συσκευή",
        "_hap._tcp." to "HomeKit",
        "_ipp._tcp." to "Εκτυπωτής",
        "_printer._tcp." to "Εκτυπωτής",
        "_pdl-datastream._tcp." to "Εκτυπωτής",
        "_spotify-connect._tcp." to "Spotify Connect",
        "_amzn-wplay._tcp." to "Fire TV",
        "_smb._tcp." to "Κοινόχρηστος φάκελος",
        "_afpovertcp._tcp." to "Κοινόχρηστος φάκελος",
        "_ssh._tcp." to "SSH",
        "_http._tcp." to "Web",
        "_workstation._tcp." to "Υπολογιστής",
    )

    /**
     * Ψάχνει υπηρεσίες mDNS και στέλνει όσες βρίσκει με τη διεύθυνση IPv4 τους.
     * Τρέχει μέχρι να ακυρωθεί η συλλογή του Flow.
     */
    fun discover(context: Context): Flow<MdnsService> = callbackFlow {
        val nsd = context.getSystemService(NsdManager::class.java)
        if (nsd == null) { close(); return@callbackFlow }

        // Σε παλιές εκδόσεις Android επιτρέπεται μόνο ένα resolve κάθε φορά.
        val resolveLock = Mutex()
        val seen = ConcurrentHashMap.newKeySet<String>()

        val listeners = SERVICE_TYPES.map { (type, label) ->
            object : NsdManager.DiscoveryListener {
                override fun onServiceFound(info: NsdServiceInfo) {
                    if (!seen.add(type + info.serviceName)) return
                    launch {
                        val resolved = resolveLock.withLock {
                            withTimeoutOrNull(3_000) { resolve(nsd, info) }
                        } ?: return@launch
                        val ip = resolved.ipv4() ?: return@launch
                        trySend(MdnsService(ip, friendlyName(resolved), label, macOf(resolved)))
                    }
                }
                override fun onServiceLost(info: NsdServiceInfo) {}
                override fun onDiscoveryStarted(serviceType: String) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            }.also { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, it) }
        }

        awaitClose {
            listeners.forEach { runCatching { nsd.stopServiceDiscovery(it) } }
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolve(nsd: NsdManager, info: NsdServiceInfo): NsdServiceInfo? =
        suspendCancellableCoroutine { cont ->
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(si: NsdServiceInfo, errorCode: Int) {
                    if (cont.isActive) cont.resume(null)
                }
                override fun onServiceResolved(si: NsdServiceInfo) {
                    if (cont.isActive) cont.resume(si)
                }
            })
        }

    @Suppress("DEPRECATION")
    private fun NsdServiceInfo.ipv4(): String? =
        if (Build.VERSION.SDK_INT >= 34) {
            hostAddresses.firstOrNull { it is Inet4Address }?.hostAddress
        } else {
            (host as? Inet4Address)?.hostAddress
        }

    private val ESCAPE = Regex("""\\(\d{3})""")
    private val RAOP_MAC = Regex("^([0-9A-Fa-f]{12})@")                           // AirPlay ήχου: "AABBCCDDEEFF@Όνομα"
    private val BRACKET_MAC = Regex("\\s*\\[([0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5})]")  // Linux: "όνομα [aa:bb:cc:dd:ee:ff]"

    /** Μερικές συσκευές ανακοινώνουν τη MAC τους μέσα στο mDNS. */
    private fun macOf(info: NsdServiceInfo): String? {
        val name = info.serviceName
        RAOP_MAC.find(name)?.let { return it.groupValues[1].chunked(2).joinToString(":").uppercase() }
        BRACKET_MAC.find(name)?.let { return it.groupValues[1].uppercase() }
        info.attributes["deviceid"]?.let { String(it, Charsets.UTF_8) }   // AirPlay
            ?.takeIf { NetTools.isValidMac(it) }?.let { return it.uppercase() }
        return null
    }

    private fun friendlyName(info: NsdServiceInfo): String {
        // Τα Chromecast/Google TV έχουν το φιλικό όνομα στο TXT πεδίο "fn".
        info.attributes["fn"]?.let { return String(it, Charsets.UTF_8) }
        // Το AirPlay ήχου έχει μορφή "AABBCCDDEEFF@Όνομα".
        return info.serviceName
            .substringAfter('@')
            .replace(ESCAPE) { it.groupValues[1].toInt().toChar().toString() } // π.χ. \032 → κενό
            .replace(BRACKET_MAC, "")
            .trim()
    }
}
