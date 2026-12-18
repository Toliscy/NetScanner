package com.example.netscanner

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class UiState(
    val net: NetInfo? = null,
    val scanning: Boolean = false,
    val progress: Float = 0f,
    val hosts: List<Host> = emptyList(),
    val error: String? = null,
    val selected: Host? = null,
    val portScanning: Boolean = false,
    val ports: List<PortResult>? = null,
)

class ScanViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(UiState(net = Scanner.currentNetwork(app)))
    val state = _state.asStateFlow()

    private var scanJob: Job? = null

    fun startScan() {
        val net = Scanner.currentNetwork(getApplication())
        if (net == null) {
            _state.update { it.copy(net = null, error = "Σύνδεσου σε Wi‑Fi για να κάνεις σάρωση.") }
            return
        }
        scanJob?.cancel()
        _state.value = UiState(net = net, scanning = true)
        val ownIp = net.address.hostAddress
        scanJob = viewModelScope.launch {
            // Το mDNS τρέχει παράλληλα με τη σάρωση IP.
            val mdnsJob = launch {
                MdnsDiscovery.discover(getApplication()).collect { svc ->
                    if (svc.ip == ownIp) return@collect
                    upsert(svc.ip) { old ->
                        val base = old ?: Host(ip = svc.ip)
                        base.copy(
                            mdnsName = base.mdnsName ?: svc.name,
                            services = (base.services + svc.label).distinct(),
                        )
                    }
                }
            }

            Scanner.scan(net).collect { event ->
                when (event) {
                    is ScanEvent.Found -> upsert(event.host.ip) { old ->
                        old?.copy(dnsName = event.host.dnsName, latencyMs = event.host.latencyMs)
                            ?: event.host
                    }
                    is ScanEvent.Progress -> _state.update {
                        it.copy(progress = event.done / event.total.toFloat())
                    }
                }
            }

            delay(2_000)          // λίγος χρόνος ακόμα για καθυστερημένες απαντήσεις mDNS
            mdnsJob.cancel()
            _state.update { it.copy(scanning = false) }
        }
    }

    /** Προσθέτει ή ενημερώνει μια συσκευή στη λίστα, ενώνοντας τα στοιχεία της. */
    private fun upsert(ip: String, transform: (Host?) -> Host) {
        _state.update { s ->
            val old = s.hosts.firstOrNull { it.ip == ip }
            val updated = transform(old)
            val hosts = (s.hosts.filterNot { it.ip == ip } + updated).sortedBy { ipSortKey(it.ip) }
            s.copy(
                hosts = hosts,
                selected = if (s.selected?.ip == ip) updated else s.selected,
            )
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        _state.update { it.copy(scanning = false) }
    }

    fun openHost(host: Host) {
        _state.update { it.copy(selected = host, ports = null, portScanning = true) }
        viewModelScope.launch {
            val ports = Scanner.scanPorts(host.ip)
            _state.update {
                if (it.selected?.ip == host.ip) it.copy(ports = ports, portScanning = false) else it
            }
        }
    }

    fun closeHost() {
        _state.update { it.copy(selected = null, ports = null, portScanning = false) }
    }
}
