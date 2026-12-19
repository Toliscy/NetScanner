package com.example.netscanner

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Αν η συσκευή έχει σελίδα web (π.χ. το router), η διεύθυνσή της. */
private fun webUrl(ip: String, ports: List<PortResult>?): String? {
    val open = ports?.map { it.port }?.toSet() ?: return null
    return when {
        443 in open -> "https://$ip"
        80 in open -> "http://$ip"
        8443 in open -> "https://$ip:8443"
        8080 in open -> "http://$ip:8080"
        8000 in open -> "http://$ip:8000"
        5000 in open -> "http://$ip:5000"
        else -> null
    }
}

@Composable
fun DeviceDetailScreen(s: UiState, vm: ScanViewModel) {
    val ip = s.selectedIp ?: return
    val host = s.hostOf(ip)
    val saved = s.saved[ip]
    val kind = s.kindOf(ip)
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    BackHandler { vm.closeHost() }

    var name by rememberSaveable(ip) { mutableStateOf(saved?.customName ?: "") }
    var notes by rememberSaveable(ip) { mutableStateOf(saved?.notes ?: "") }
    var mac by rememberSaveable(ip) { mutableStateOf(saved?.mac ?: s.macOf(ip) ?: "") }
    val detectedMac = s.macOf(ip)
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.ACCESS_FINE_LOCATION] == true) vm.loadRouterMac(userAsked = true)
        else Toast.makeText(context, "Χρειάζεται «Ακριβής» τοποθεσία για τη MAC του router", Toast.LENGTH_LONG).show()
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(onClick = vm::closeHost) { Text("← Πίσω") }

        // ----- Κεφαλίδα -----
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(kind.emoji, fontSize = 44.sp)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(s.nameOf(ip), style = MaterialTheme.typography.headlineSmall)
                Text("$ip · ${kind.label}", style = MaterialTheme.typography.bodyMedium)
                Text(
                    when {
                        host != null && kind == DeviceKind.THIS -> "Σε σύνδεση"
                        host?.latencyMs != null -> "Σε σύνδεση · ${host.latencyMs} ms"
                        host != null -> "Σε σύνδεση (μέσω mDNS)"
                        saved != null -> "Εκτός σύνδεσης · τελευταία φορά ${formatTime(saved.lastSeen)}"
                        else -> "Εκτός σύνδεσης"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (host != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        host?.services?.takeIf { it.isNotEmpty() }?.let {
            Text("Υπηρεσίες: " + it.joinToString(", "), style = MaterialTheme.typography.bodySmall)
        }
        // ----- MAC -----
        if (detectedMac != null) {
            Text(
                "MAC: $detectedMac" + (VendorDb.describe(detectedMac)?.let { " · $it" } ?: ""),
                style = MaterialTheme.typography.bodySmall,
            )
        } else if (kind == DeviceKind.ROUTER) {
            OutlinedButton(onClick = {
                if (hasLocationPermission(context)) vm.loadRouterMac(userAsked = true)
                else permissionLauncher.launch(arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                ))
            }) { Text("Εμφάνιση MAC (θέλει άδεια τοποθεσίας)") }
        } else if (kind != DeviceKind.THIS) {
            Text(
                if (kind == DeviceKind.PHONE) "MAC: κρυφή (τα κινητά χρησιμοποιούν τυχαία MAC)"
                else "MAC: δεν τη δημοσιεύει η συσκευή",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        saved?.let {
            Text("Πρώτη φορά: ${formatTime(it.firstSeen)}", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        // ----- Γρήγορες ενέργειες -----
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                clipboard.setText(AnnotatedString(ip))
                Toast.makeText(context, "Αντιγράφηκε: $ip", Toast.LENGTH_SHORT).show()
            }) { Text("Αντιγραφή IP") }
            webUrl(ip, s.ports)?.let { url ->
                Button(onClick = {
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, "Δεν βρέθηκε browser", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("Άνοιγμα σελίδας") }
            }
        }

        // ----- Παρακολούθηση παρουσίας -----
        if (kind != DeviceKind.THIS && kind != DeviceKind.ROUTER) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Παρακολούθηση στο «Σπίτι»")
                    Text("Δες πότε έρχεται και φεύγει", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = saved?.tracked == true, onCheckedChange = { vm.setTracked(ip, it) })
            }
        }

        // ----- Όνομα & σημειώσεις -----
        Section("Όνομα & σημειώσεις") {
            OutlinedTextField(
                value = name, onValueChange = { name = it },
                label = { Text("Δικό σου όνομα") },
                placeholder = { Text(host?.mdnsName ?: host?.dnsName ?: saved?.lastName ?: "π.χ. Laptop Γιώργου") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = notes, onValueChange = { notes = it },
                label = { Text("Σημειώσεις") },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = { vm.updateDevice(ip, name, notes) }) { Text("Αποθήκευση") }
        }

        // ----- Θύρες -----
        Section("Ανοιχτές θύρες") {
            val ports = s.ports
            when {
                host == null -> Text("Η συσκευή δεν είναι συνδεδεμένη τώρα.")
                s.portScanning -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("Έλεγχος θυρών…")
                }
                ports.isNullOrEmpty() -> Text("Δεν βρέθηκαν ανοιχτές θύρες από τις συνηθισμένες.")
                else -> ports.forEach { Text("${it.port}  ·  ${it.service}") }
            }
            if (host != null && !s.portScanning) {
                TextButton(onClick = vm::scanPorts) { Text("Έλεγχος ξανά") }
            }
        }

        // ----- Ping -----
        Section("Ping") {
            s.pingResults.forEachIndexed { i, ms ->
                Text("${i + 1}.  " + (ms?.let { "$it ms" } ?: "χωρίς απάντηση"))
            }
            val ok = s.pingResults.filterNotNull()
            if (!s.pinging && s.pingResults.isNotEmpty()) {
                Text(
                    if (ok.isEmpty()) "Η συσκευή δεν απάντησε."
                    else "Απάντησε ${ok.size}/${s.pingResults.size} · μέσος όρος ${ok.average().toLong()} ms",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Button(onClick = vm::ping, enabled = !s.pinging) {
                Text(if (s.pinging) "Γίνεται ping…" else "Ping")
            }
        }

        // ----- Wake-on-LAN -----
        if (kind != DeviceKind.THIS && kind != DeviceKind.ROUTER) {
            Section("Wake‑on‑LAN") {
                Text(
                    if (detectedMac != null) "Ξυπνάει έναν υπολογιστή που είναι σε αναστολή. Η MAC συμπληρώθηκε αυτόματα· πρέπει μόνο να έχεις ενεργό το Wake‑on‑LAN στον υπολογιστή."
                    else "Ξυπνάει έναν υπολογιστή που είναι σε αναστολή. Πρέπει να το έχεις ενεργοποιήσει στον υπολογιστή και να γράψεις τη MAC του (τη βρίσκεις στις ρυθμίσεις δικτύου του ή στο router).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = mac, onValueChange = { mac = it },
                    label = { Text("MAC") },
                    placeholder = { Text("AA:BB:CC:DD:EE:FF") },
                    singleLine = true,
                    isError = mac.isNotBlank() && !NetTools.isValidMac(mac),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(onClick = { vm.wake(ip, mac) }, enabled = NetTools.isValidMac(mac)) { Text("Ξύπνημα") }
            }
        }

        if (saved != null && kind != DeviceKind.THIS) {
            TextButton(
                onClick = { vm.forget(ip) },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text("Διαγραφή από το ιστορικό") }
        }
    }
}

@Composable
fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}
