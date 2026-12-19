package com.example.netscanner

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale

private fun Double.mbps() = String.format(Locale.US, "%.1f Mbps", this)

@Composable
fun ToolsScreen(s: UiState, vm: ScanViewModel) {
    LaunchedEffect(Unit) { vm.refreshNetwork() }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Εργαλεία", style = MaterialTheme.typography.headlineSmall)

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

        Section("Τεστ ταχύτητας") {
            val sp = s.speed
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
                "Μετράει με 4 παράλληλες συνδέσεις στους servers της Cloudflare, 10 δευτ. για λήψη και 10 για αποστολή. " +
                    "Μικρές διαφορές από τεστ σε τεστ είναι φυσιολογικές (Wi‑Fi, άλλες συσκευές). " +
                    "Σε γρήγορη σύνδεση μπορεί να χρησιμοποιήσει πάνω από 100 MB.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontWeight = FontWeight.Medium)
    }
}
