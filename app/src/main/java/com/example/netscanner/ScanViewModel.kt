package com.example.netscanner

import android.app.Application
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import androidx.glance.appwidget.updateAll
import kotlinx.coroutines.flow.catch

data class SpeedState(
    val running: Boolean = false,
    val phase: String? = null,
    val pingMs: Long? = null,
    val downMbps: Double? = null,
    val upMbps: Double? = null,
    val liveMbps: Double? = null,
    val error: String? = null,
    val server: String? = null,
)

data class UiState(
    val net: NetInfo? = null,
    // Σάρωση
    val scanning: Boolean = false,
    val progress: Float = 0f,
    val hasScanned: Boolean = false,
    val hosts: List<Host> = emptyList(),
    // Ιστορικό
    val saved: Map<String, SavedDevice> = emptyMap(),
    val knownBefore: Set<String> = emptySet(),
    val error: String? = null,
    // Οθόνη συσκευής
    val selectedIp: String? = null,
    val portScanning: Boolean = false,
    val ports: List<PortResult>? = null,
    val pinging: Boolean = false,
    val pingResults: List<Long?> = emptyList(),
    // Εργαλεία
    val routerMac: String? = null,
    val publicIp: String? = null,
    val publicIpLoading: Boolean = false,
    val speed: SpeedState = SpeedState(),
    val dnsLoading: Boolean = false,
    val dnsResult: DnsResult? = null,
    val dnsError: String? = null,
    val tracing: Boolean = false,
    val hops: List<Hop> = emptyList(),
    val traceError: String? = null,
    // Ποιος είναι σπίτι
    val presence: Presence = Presence(),
    // Αυτόματη σάρωση
    val bgScan: Boolean = false,
    val bgInterval: Int = 30,
    val notifyNew: Boolean = true,
    // Μήνυμα για Toast
    val message: String? = null,
)

fun UiState.hostOf(ip: String): Host? = hosts.firstOrNull { it.ip == ip }

/** Το όνομα που δείχνουμε: πρώτα αυτό που έδωσε ο χρήστης, μετά mDNS, DNS, το τελευταίο γνωστό. */
fun UiState.nameOf(ip: String): String {
    val s = saved[ip]
    val h = hostOf(ip)
    return s?.customName ?: h?.mdnsName ?: h?.netbiosName ?: h?.dnsName ?: s?.lastName ?: ip
}

/** Η MAC της συσκευής, αν τη βρήκαμε (ή την έγραψε ο χρήστης για Wake‑on‑LAN). */
fun UiState.macOf(ip: String): String? =
    hostOf(ip)?.mac ?: routerMac?.takeIf { ip == net?.gateway } ?: saved[ip]?.mac

fun UiState.vendorOf(ip: String): String? = macOf(ip)?.let { VendorDb.describe(it) }

fun UiState.kindOf(ip: String): DeviceKind =
    classify(ip, hostOf(ip), saved[ip], net, macOf(ip)?.let { VendorDb.vendorOf(it) })

/** Καινούρια = δεν την είχαμε δει ποτέ σε αυτό το δίκτυο (από τη 2η σάρωση και μετά). */
fun UiState.isNew(ip: String): Boolean =
    knownBefore.isNotEmpty() && ip !in knownBefore && hostOf(ip) != null

class ScanViewModel(app: Application) : AndroidViewModel(app) {

    private val store = DeviceStore(app)
    private val settings = AppSettings(app)

    private val _state = MutableStateFlow(initialState())
    val state = _state.asStateFlow()

    private var scanJob: Job? = null
    private var portJob: Job? = null
    private var pingJob: Job? = null
    private var speedJob: Job? = null
    private var traceJob: Job? = null

    /** Παρακολουθεί αλλαγές δικτύου (π.χ. άλλαξες Wi‑Fi από τις γρήγορες ρυθμίσεις). */
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = onNetworkEvent()
        override fun onLost(network: Network) = onNetworkEvent()
        override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = onNetworkEvent()
    }

    init {
        viewModelScope.launch(Dispatchers.IO) { VendorDb.load(app) }
        runCatching {
            app.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(networkCallback)
        }
    }

    override fun onCleared() {
        runCatching {
            getApplication<Application>().getSystemService(ConnectivityManager::class.java)
                ?.unregisterNetworkCallback(networkCallback)
        }
    }

    private fun onNetworkEvent() {
        viewModelScope.launch(Dispatchers.Main) {
            val net = Scanner.currentNetwork(getApplication())
            if (net?.id != _state.value.net?.id) switchNetwork(net)
        }
    }

    /** Άλλαξε δίκτυο: σταματά ό,τι τρέχει και δείχνει μόνο τα δεδομένα του νέου δικτύου. */
    private fun switchNetwork(net: NetInfo?) {
        scanJob?.cancel(); portJob?.cancel(); pingJob?.cancel()
        _state.update {
            it.copy(
                net = net,
                saved = net?.let { n -> ScanEngine.loadDevices(getApplication(), n) }.orEmpty(),
                presence = net?.let { n -> ScanEngine.loadPresence(getApplication(), n) } ?: Presence(),
                routerMac = readRouterMac(getApplication()),
                hosts = emptyList(), hasScanned = false, knownBefore = emptySet(),
                scanning = false, progress = 0f, error = null,
                selectedIp = null, ports = null, portScanning = false, pingResults = emptyList(), pinging = false,
            )
        }
    }

    private fun initialState(): UiState {
        val net = Scanner.currentNetwork(getApplication())
        return UiState(
            net = net,
            saved = net?.let { ScanEngine.loadDevices(getApplication(), it) }.orEmpty(),
            presence = net?.let { ScanEngine.loadPresence(getApplication(), it) } ?: Presence(),
            routerMac = readRouterMac(getApplication()),
            bgScan = settings.backgroundScan,
            bgInterval = settings.intervalMin,
            notifyNew = settings.notifyNew,
        )
    }

    /**
     * Ξαναδιαβάζει δίκτυο, ιστορικό και παρουσία από τον δίσκο — π.χ. όταν ανοίγεις την εφαρμογή
     * αφού έχει γίνει σάρωση στο παρασκήνιο.
     */
    fun reloadFromDisk() {
        val net = Scanner.currentNetwork(getApplication())
        if (net?.id != _state.value.net?.id) return switchNetwork(net)
        if (_state.value.scanning || net == null) return
        _state.update {
            it.copy(
                net = net,
                saved = ScanEngine.loadDevices(getApplication(), net),
                presence = ScanEngine.loadPresence(getApplication(), net),
                routerMac = readRouterMac(getApplication()) ?: it.routerMac,
            )
        }
    }

    /** Διαβάζει τη MAC του router (αν έχει δοθεί άδεια τοποθεσίας). */
    fun loadRouterMac(userAsked: Boolean = false) {
        val mac = readRouterMac(getApplication())
        _state.update { it.copy(routerMac = mac ?: it.routerMac) }
        if (mac != null) _state.value.net?.gateway?.let { gw -> editSaved(gw) { it.copy(mac = it.mac ?: mac) } }
        if (userAsked && mac == null) toast("Άνοιξε την Τοποθεσία στο κινητό και ξαναδοκίμασε")
    }

    // ---------------- Σάρωση ----------------

    fun startScan() {
        val net = Scanner.currentNetwork(getApplication())
        if (net == null) {
            _state.update { it.copy(net = null, error = "Σύνδεσου σε Wi‑Fi για να κάνεις σάρωση.") }
            return
        }
        scanJob?.cancel()
        val saved = ScanEngine.loadDevices(getApplication(), net)
        val self = ScanEngine.selfHost(net)
        _state.update {
            it.copy(
                net = net, scanning = true, progress = 0f, error = null,
                hosts = listOf(self), saved = saved, knownBefore = saved.keys,
                routerMac = readRouterMac(getApplication()) ?: it.routerMac,
            )
        }

        scanJob = viewModelScope.launch {
            // Το mDNS τρέχει παράλληλα με τη σάρωση IP.
            val mdnsJob = launch {
                MdnsDiscovery.discover(getApplication()).collect { svc ->
                    upsertHost(svc.ip) { old -> ScanEngine.mergeMdns(old, svc) }
                }
            }

            Scanner.scan(net).collect { event ->
                when (event) {
                    is ScanEvent.Found -> upsertHost(event.host.ip) { old -> ScanEngine.mergeFound(old, event.host) }
                    is ScanEvent.Progress -> _state.update {
                        it.copy(progress = event.done / event.total.toFloat())
                    }
                }
            }

            delay(2_000)          // λίγος χρόνος ακόμα για καθυστερημένες απαντήσεις mDNS
            mdnsJob.cancel()
            finishScan()
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        finishScan()
    }

    private fun finishScan() {
        _state.update { it.copy(scanning = false, hasScanned = true) }
        rememberHosts()
    }

    private fun upsertHost(ip: String, transform: (Host?) -> Host) {
        _state.update { s ->
            if (s.net?.contains(ip) == false) return@update s       // άσχετη IP (άλλο δίκτυο/VPN)
            val old = s.hostOf(ip)
            val updated = transform(old)
            s.copy(hosts = (s.hosts.filterNot { it.ip == ip } + updated).sortedBy { ipSortKey(it.ip) })
        }
    }

    /** Γράφει στο ιστορικό και στην παρουσία όσες συσκευές βρέθηκαν τώρα, και ενημερώνει το widget. */
    private fun rememberHosts() {
        val s = _state.value
        val net = s.net ?: return
        if (!ScanEngine.stillOn(getApplication(), net)) return       // άλλαξε δίκτυο στη μέση
        val result = ScanEngine.record(getApplication(), net, s.hosts, s.routerMac)
        _state.update { it.copy(saved = result.saved, presence = result.presence) }
        viewModelScope.launch { runCatching { NetWidget().updateAll(getApplication()) } }
    }

    private fun editSaved(ip: String, transform: (SavedDevice) -> SavedDevice) {
        val net = _state.value.net ?: return
        val now = System.currentTimeMillis()
        val saved = _state.value.saved.toMutableMap()
        saved[ip] = transform(saved[ip] ?: SavedDevice(ip = ip, firstSeen = now, lastSeen = now))
        store.save(net.id, saved)
        _state.update { it.copy(saved = saved) }
    }

    // ---------------- Οθόνη συσκευής ----------------

    fun openHost(ip: String) {
        pingJob?.cancel()
        _state.update { it.copy(selectedIp = ip, ports = null, pingResults = emptyList(), pinging = false) }
        if (_state.value.hostOf(ip) != null) scanPorts() else _state.update { it.copy(portScanning = false) }
    }

    fun closeHost() {
        portJob?.cancel(); pingJob?.cancel()
        _state.update { it.copy(selectedIp = null, ports = null, portScanning = false, pinging = false) }
    }

    fun scanPorts() {
        val ip = _state.value.selectedIp ?: return
        portJob?.cancel()
        _state.update { it.copy(portScanning = true, ports = null) }
        portJob = viewModelScope.launch {
            val ports = Scanner.scanPorts(ip)
            _state.update { if (it.selectedIp == ip) it.copy(ports = ports, portScanning = false) else it }
        }
    }

    fun ping() {
        val ip = _state.value.selectedIp ?: return
        pingJob?.cancel()
        _state.update { it.copy(pinging = true, pingResults = emptyList()) }
        pingJob = viewModelScope.launch {
            Scanner.ping(ip).collect { ms ->
                _state.update { if (it.selectedIp == ip) it.copy(pingResults = it.pingResults + ms) else it }
            }
            _state.update { it.copy(pinging = false) }
        }
    }

    fun updateDevice(ip: String, name: String, notes: String) {
        editSaved(ip) { it.copy(customName = name.trim().ifEmpty { null }, notes = notes.trim().ifEmpty { null }) }
        toast("Αποθηκεύτηκε")
    }

    fun wake(ip: String, mac: String) {
        val net = _state.value.net ?: return toast("Σύνδεσου πρώτα σε Wi‑Fi")
        if (!NetTools.isValidMac(mac)) return toast("Η MAC πρέπει να είναι σαν AA:BB:CC:DD:EE:FF")
        val clean = mac.trim().uppercase().replace('-', ':')
        editSaved(ip) { it.copy(mac = clean) }
        viewModelScope.launch {
            runCatching { NetTools.wakeOnLan(clean, Scanner.broadcastOf(net)) }
                .onSuccess { toast("Στάλθηκε σήμα αφύπνισης") }
                .onFailure { toast("Αποτυχία: ${it.message}") }
        }
    }

    fun forget(ip: String) {
        val net = _state.value.net ?: return
        val saved = _state.value.saved - ip
        store.save(net.id, saved)
        _state.update { it.copy(saved = saved, knownBefore = it.knownBefore - ip) }
        closeHost()
        toast("Διαγράφηκε από το ιστορικό")
    }

    fun setTracked(ip: String, tracked: Boolean) {
        editSaved(ip) { it.copy(tracked = tracked) }
    }

    // ---------------- Αυτόματη σάρωση ----------------

    fun setBackgroundScan(enabled: Boolean) {
        settings.backgroundScan = enabled
        BackgroundScan.apply(getApplication())
        _state.update { it.copy(bgScan = enabled) }
    }

    fun setInterval(minutes: Int) {
        settings.intervalMin = minutes
        BackgroundScan.apply(getApplication())
        _state.update { it.copy(bgInterval = minutes) }
    }

    fun setNotifyNew(enabled: Boolean) {
        settings.notifyNew = enabled
        _state.update { it.copy(notifyNew = enabled) }
    }

    // ---------------- Εργαλεία ----------------

    fun lookupDns(query: String) {
        if (query.isBlank()) return
        _state.update { it.copy(dnsLoading = true, dnsError = null) }
        viewModelScope.launch {
            runCatching { dnsLookup(getApplication(), query, _state.value.publicIp) }
                .onSuccess { r -> _state.update { it.copy(dnsResult = r, dnsLoading = false, publicIp = r.publicIp ?: it.publicIp) } }
                .onFailure { _state.update { it.copy(dnsResult = null, dnsLoading = false, dnsError = "Δεν βρέθηκε: ${query.trim()}") } }
        }
    }

    fun startTrace(host: String) {
        if (host.isBlank()) return
        traceJob?.cancel()
        _state.update { it.copy(tracing = true, hops = emptyList(), traceError = null) }
        traceJob = viewModelScope.launch {
            Traceroute.run(host.trim())
                .catch { e -> _state.update { it.copy(traceError = "Αποτυχία: ${e.message ?: "άγνωστο σφάλμα"}") } }
                .collect { hop -> _state.update { it.copy(hops = it.hops + hop) } }
            _state.update { it.copy(tracing = false) }
        }
    }

    fun stopTrace() {
        traceJob?.cancel()
        _state.update { it.copy(tracing = false) }
    }

    fun fetchPublicIp() {
        _state.update { it.copy(publicIpLoading = true) }
        viewModelScope.launch {
            val ip = runCatching { NetTools.publicIp() }.getOrNull()
            _state.update { it.copy(publicIp = ip ?: it.publicIp, publicIpLoading = false) }
            if (ip == null) toast("Δεν βρέθηκε. Έχεις ίντερνετ;")
        }
    }

    fun startSpeedTest() {
        speedJob?.cancel()
        _state.update { it.copy(speed = SpeedState(running = true, phase = "Ping")) }
        fun speed(f: (SpeedState) -> SpeedState) = _state.update { it.copy(speed = f(it.speed)) }

        speedJob = viewModelScope.launch {
            launch { NetTools.serverName()?.let { name -> speed { it.copy(server = name) } } }
            try {
                val ping = NetTools.latency()
                speed { it.copy(pingMs = ping, phase = "Λήψη") }
                val down = NetTools.download { live -> speed { it.copy(liveMbps = live) } }
                speed { it.copy(downMbps = down, liveMbps = null, phase = "Αποστολή") }
                val up = NetTools.upload { live -> speed { it.copy(liveMbps = live) } }
                speed { it.copy(upMbps = up, liveMbps = null, phase = null, running = false) }
                if (_state.value.speed.server == null) {    // αν δεν βρέθηκε στην αρχή, μία ακόμα προσπάθεια
                    NetTools.serverName()?.let { name -> speed { it.copy(server = name) } }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                speed { it.copy(running = false, phase = null, liveMbps = null, error = "Αποτυχία: ${e.message ?: "χωρίς σύνδεση"}") }
            }
        }
    }

    fun stopSpeedTest() {
        speedJob?.cancel()
        _state.update { it.copy(speed = it.speed.copy(running = false, phase = null, liveMbps = null)) }
    }

    // ---------------- Μηνύματα ----------------

    private fun toast(msg: String) = _state.update { it.copy(message = msg) }

    fun consumeMessage() = _state.update { it.copy(message = null) }
}
