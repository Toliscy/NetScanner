package com.example.netscanner

import android.content.Context
import android.os.Build
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** Λογική σάρωσης που μοιράζονται η εφαρμογή, η σάρωση στο παρασκήνιο και το widget. */
object ScanEngine {

    fun selfHost(net: NetInfo) = Host(ip = net.ip, dnsName = Build.MODEL, latencyMs = 0)

    /** Το ιστορικό του δικτύου, χωρίς συσκευές που δεν ανήκουν σε αυτό (καθαρίζει παλιά μπερδέματα). */
    fun loadDevices(context: Context, net: NetInfo): Map<String, SavedDevice> =
        DeviceStore(context).load(net.id).filterKeys { net.contains(it) }

    fun loadPresence(context: Context, net: NetInfo): Presence {
        val p = PresenceStore(context).load(net.id)
        return p.copy(
            lastIps = p.lastIps.filter { net.contains(it) }.toSet(),
            intervals = p.intervals.filterKeys { net.contains(it) },
        )
    }

    /** Είμαστε ακόμα στο ίδιο δίκτυο; (για να μη γραφτούν αποτελέσματα στο λάθος ιστορικό) */
    fun stillOn(context: Context, net: NetInfo): Boolean = Scanner.currentNetwork(context)?.id == net.id

    /** Ενώνει μια απάντηση mDNS με ό,τι ξέρουμε ήδη για τη συσκευή. */
    fun mergeMdns(old: Host?, svc: MdnsService): Host {
        val base = old ?: Host(ip = svc.ip)
        return base.copy(
            mdnsName = base.mdnsName ?: svc.name,
            services = (base.services + svc.label).distinct(),
            mac = base.mac ?: svc.mac,
        )
    }

    /** Ενώνει μια απάντηση της σάρωσης IP με ό,τι ξέρουμε ήδη για τη συσκευή. */
    fun mergeFound(old: Host?, found: Host): Host =
        old?.copy(
            dnsName = found.dnsName ?: old.dnsName,
            latencyMs = found.latencyMs,
            netbiosName = found.netbiosName ?: old.netbiosName,
            mac = old.mac ?: found.mac,
        ) ?: found

    /** Πλήρης σάρωση χωρίς οθόνη (για το παρασκήνιο). Διαρκεί περίπου 10–15 δευτ. */
    suspend fun fullScan(context: Context, net: NetInfo): List<Host> = coroutineScope {
        val hosts = ConcurrentHashMap<String, Host>()
        hosts[net.ip] = selfHost(net)
        val mdns = launch {
            MdnsDiscovery.discover(context).collect { svc ->
                hosts.compute(svc.ip) { _, old -> mergeMdns(old, svc) }
            }
        }
        Scanner.scan(net).collect { event ->
            if (event is ScanEvent.Found) hosts.compute(event.host.ip) { _, old -> mergeFound(old, event.host) }
        }
        delay(2_000)
        mdns.cancel()
        hosts.values.filter { net.contains(it.ip) }.sortedBy { ipSortKey(it.ip) }
    }

    /** Όνομα για ειδοποιήσεις, όταν δεν υπάρχει ακόμα δικό σου όνομα. */
    fun label(host: Host): String {
        val name = host.mdnsName ?: host.netbiosName ?: host.dnsName
        val vendor = host.mac?.let { VendorDb.describe(it) }
        return when {
            name != null && vendor != null -> "$name ($vendor)"
            name != null -> name
            vendor != null -> "${host.ip} ($vendor)"
            else -> host.ip
        }
    }

    class RecordResult(
        val saved: Map<String, SavedDevice>,
        val presence: Presence,
        val newHosts: List<Host>,      // συσκευές που δεν είχαμε ξαναδεί
        val hadHistory: Boolean,       // false στην πρώτη σάρωση ενός δικτύου
    )

    /**
     * Καταγράφει το αποτέλεσμα μιας σάρωσης: ιστορικό συσκευών, παρουσία ("ποιος είναι σπίτι")
     * και τα στοιχεία του widget.
     */
    fun record(context: Context, net: NetInfo, hosts: List<Host>, routerMac: String?): RecordResult {
        val store = DeviceStore(context)
        val now = System.currentTimeMillis()
        val before = loadDevices(context, net)
        val saved = before.toMutableMap()
        hosts.filter { net.contains(it.ip) }.forEach { h ->
            val old = saved[h.ip] ?: SavedDevice(ip = h.ip, firstSeen = now, lastSeen = now)
            val mac = h.mac ?: routerMac?.takeIf { h.ip == net.gateway }
            saved[h.ip] = old.copy(
                lastSeen = now,
                lastName = h.mdnsName ?: h.netbiosName ?: h.dnsName ?: old.lastName,
                kind = classify(h.ip, h, old, net, mac?.let { VendorDb.vendorOf(it) }).name,
                mac = old.mac ?: mac,
            )
        }
        store.save(net.id, saved)

        val online = hosts.map { it.ip }.filter { net.contains(it) }.toSet() - net.ip
        val presence = PresenceStore(context).record(net.id, online, now, AppSettings(context).presenceGapMs)

        val newHosts = if (before.isEmpty()) emptyList()
        else hosts.filter { it.ip !in before && it.ip != net.ip && net.contains(it.ip) }
        WidgetState.save(context, WidgetSummary(time = now, count = hosts.size, newCount = newHosts.size))

        return RecordResult(saved, presence, newHosts, before.isNotEmpty())
    }
}
