package com.example.netscanner

import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.util.Locale

private fun Double.mbps() = String.format(Locale.US, "%.1f Mbps", this)

@Composable
fun ToolsScreen(s: UiState, vm: ScanViewModel) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { vm.reloadFromDisk() }

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) Toast.makeText(context, "Χωρίς άδεια δεν μπορώ να στείλω ειδοποιήσεις", Toast.LENGTH_LONG).show()
    }
    fun askNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 && !Notifier.canNotify(context)) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Εργαλεία", style = MaterialTheme.typography.headlineSmall)

        // ----- Αυτόματη σάρωση -----
        Section("Αυτόματη σάρωση") {
            SwitchRow("Σάρωση στο παρασκήνιο", s.bgScan) { on ->
                vm.setBackgroundScan(on)
                if (on && s.notifyNew) askNotificationsIfNeeded()
            }
            if (s.bgScan) {
                Text("Κάθε:", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(15, 30, 60).forEach { m ->
                        FilterChip(selected = s.bgInterval == m, onClick = { vm.setInterval(m) }, label = { Text("$m λεπ.") })
                    }
                }
                SwitchRow("Ειδοποίηση για νέες συσκευές", s.notifyNew) { on ->
                    vm.setNotifyNew(on)
                    if (on) askNotificationsIfNeeded()
                }
            }
            Text(
                "Τρέχει μόνο όταν είσαι σε Wi‑Fi. Τροφοδοτεί το «Σπίτι» και το widget. " +
                    "Το Android μπορεί να καθυστερεί τις σαρώσεις για να γλιτώσει μπαταρία.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // ----- Δίκτυο -----
        Section("Το δίκτυό σου") {
            val net = s.net
            if (net == null) {
                Text("Δεν είσαι συνδεδεμένος σε Wi‑Fi.")
            } else {
                InfoRow("IP κινητού", net.ip)
                InfoRow("Router", net.gateway ?: "—")
                InfoRow("Μάσκα δικτύου", "/${net.prefix}")
            }
            InfoRow("Δημόσια IP", s.publicIp ?: "—")
            OutlinedButton(onClick = vm::fetchPublicIp, enabled = !s.publicIpLoading) {
                Text(if (s.publicIpLoading) "Αναζήτηση…" else "Εύρεση δημόσιας IP")
            }
        }

        // ----- Τεστ ταχύτητας -----
        Section("Τεστ ταχύτητας") {
            val sp = s.speed
            sp.server?.let { InfoRow("Server", it) }
            InfoRow("Ping", sp.pingMs?.let { "$it ms" } ?: "—")
            InfoRow("Λήψη", sp.downMbps?.mbps() ?: if (sp.phase == "Λήψη") sp.liveMbps?.mbps() ?: "…" else "—")
            InfoRow("Αποστολή", sp.upMbps?.mbps() ?: if (sp.phase == "Αποστολή") sp.liveMbps?.mbps() ?: "…" else "—")
            if (sp.running) {
                Text("Μέτρηση: ${sp.phase}…", style = MaterialTheme.typography.bodySmall)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            sp.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(onClick = { if (sp.running) vm.stopSpeedTest() else vm.startSpeedTest() }) {
                Text(if (sp.running) "Διακοπή" else "Έναρξη τεστ")
            }
            Text(
                "Μετράει με 8 παράλληλες συνδέσεις προς την Cloudflare, 10 δευτ. για λήψη και 10 για αποστολή. " +
                    "Αν ο server είναι στο εξωτερικό, δείχνει την ταχύτητα προς το ίντερνετ έξω από την Κύπρο· " +
                    "τεστ με server στην Κύπρο (π.χ. Speedtest προς Λευκωσία) βγάζουν συνήθως περισσότερα. " +
                    "Σε γρήγορη σύνδεση μπορεί να χρησιμοποιήσει πάνω από 100 MB.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // ----- DNS -----
        Section("DNS lookup") {
            var query by rememberSaveable { mutableStateOf("google.com") }
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                label = { Text("Όνομα ή IP") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { vm.lookupDns(query) }),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = { vm.lookupDns(query) }, enabled = !s.dnsLoading) {
                Text(if (s.dnsLoading) "Αναζήτηση…" else "Αναζήτηση")
            }
            s.dnsError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            s.dnsResult?.let { r -> DnsResultView(r) }
        }

        // ----- Traceroute -----
        Section("Traceroute") {
            var host by rememberSaveable { mutableStateOf("google.com") }
            OutlinedTextField(
                value = host, onValueChange = { host = it },
                label = { Text("Προορισμός") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { vm.startTrace(host) }),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = { if (s.tracing) vm.stopTrace() else vm.startTrace(host) }) {
                Text(if (s.tracing) "Διακοπή" else "Έναρξη")
            }
            s.traceError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            s.hops.forEach { hop ->
                Row {
                    Text("%2d".format(hop.ttl), fontFamily = FontFamily.Monospace, modifier = Modifier.width(32.dp))
                    Text(hop.ip ?: "*", fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                    Text(hop.ms?.let { "$it ms" } ?: "", fontFamily = FontFamily.Monospace)
                }
            }
            if (s.tracing) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(
                "Δείχνει από ποιους routers περνάνε τα δεδομένα σου μέχρι τον προορισμό. «*» σημαίνει ότι ο router δεν απαντά — είναι συνηθισμένο.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DnsResultView(r: DnsResult) {
    r.reverseName?.let { InfoRow("Όνομα", it) }
    r.results.forEach { res ->
        Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(res.label, fontWeight = FontWeight.Medium)
                Text(res.ms?.let { "$it ms" } ?: "—", fontWeight = FontWeight.Medium)
            }
            Text(res.server, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (res.error != null) {
                Text(res.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            } else {
                res.addresses.forEach { Text(it, fontFamily = FontFamily.Monospace) }
                val extra = listOfNotNull(
                    res.ttl?.let { "TTL ${formatTtl(it)}" },
                    res.cname?.let { "ψευδώνυμο του $it" },
                )
                if (extra.isNotEmpty()) {
                    Text(extra.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    val differ = r.results.filter { it.addresses.isNotEmpty() }.map { it.addresses.toSet() }.distinct().size > 1
    if (differ) {
        Text(
            "ℹ️ Οι servers δίνουν διαφορετικές IP. Είναι φυσιολογικό για μεγάλα sites· για δικό σου όνομα σημαίνει ότι κάποιος έχει ακόμα παλιά τιμή μέχρι να λήξει το TTL.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    when (r.pointsToPublicIp) {
        true -> Text("✅ Δείχνει στη δημόσια IP σου (${r.publicIp})", fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.primary)
        false -> Text(
            "Δεν δείχνει στη δημόσια IP σου (${r.publicIp}). Αν είναι δικό σου όνομα (π.χ. DuckDNS), δεν έχει ενημερωθεί.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        null -> {}
    }
}

private fun formatTtl(sec: Int): String = when {
    sec < 60 -> "$sec δευτ."
    sec < 3600 -> "${sec / 60} λεπ."
    sec < 86_400 -> "${sec / 3600} ώρ."
    else -> "${sec / 86_400} μέρ."
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontWeight = FontWeight.Medium)
    }
}
