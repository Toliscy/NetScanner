package com.example.netscanner

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val colors = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            MaterialTheme(colorScheme = colors) {
                Surface(Modifier.fillMaxSize()) { ScanScreen() }
            }
        }
    }
}

@Composable
fun ScanScreen(vm: ScanViewModel = viewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()

    Column(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .padding(16.dp)
    ) {
        Text("Σαρωτής δικτύου", style = MaterialTheme.typography.headlineSmall)
        Text(
            s.net?.let { "Αυτή η συσκευή: ${it.address.hostAddress}/${it.prefix}" }
                ?: "Δεν βρέθηκε σύνδεση Wi‑Fi",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        Spacer(Modifier.height(12.dp))
        Button(
            onClick = { if (s.scanning) vm.stopScan() else vm.startScan() },
            modifier = Modifier.fillMaxWidth()
        ) { Text(if (s.scanning) "Διακοπή" else "Σάρωση") }

        if (s.scanning) {
            LinearProgressIndicator(
                progress = { s.progress },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            )
        }

        Text(
            "${s.hosts.size} συσκευές",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(vertical = 12.dp)
        )

        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(s.hosts, key = { it.ip }) { host ->
                Card(onClick = { vm.openHost(host) }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(host.displayName, style = MaterialTheme.typography.titleMedium)
                        if (host.displayName != host.ip) {
                            Text(host.ip, style = MaterialTheme.typography.bodySmall)
                        }
                        if (host.services.isNotEmpty()) {
                            Text(
                                host.services.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Text(
                            host.latencyMs?.let { "$it ms" } ?: "βρέθηκε μέσω mDNS",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    s.selected?.let { host ->
        AlertDialog(
            onDismissRequest = vm::closeHost,
            confirmButton = { TextButton(onClick = vm::closeHost) { Text("Κλείσιμο") } },
            title = { Text(host.displayName) },
            text = {
                val ports = s.ports
                Column {
                Text(host.ip, style = MaterialTheme.typography.bodySmall)
                if (host.services.isNotEmpty()) {
                    Text(
                        "Υπηρεσίες: " + host.services.joinToString(", "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Spacer(Modifier.height(12.dp))
                when {
                    s.portScanning -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("Έλεγχος θυρών…")
                    }
                    ports.isNullOrEmpty() -> Text("Δεν βρέθηκαν ανοιχτές θύρες από τις συνηθισμένες.")
                    else -> Column {
                        Text("Ανοιχτές θύρες:", style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(4.dp))
                        ports.forEach { Text("${it.port}  ·  ${it.service}") }
                    }
                }
                }
            }
        )
    }
}
