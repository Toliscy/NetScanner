package com.example.netscanner

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun DevicesScreen(s: UiState, vm: ScanViewModel) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val copy: (String) -> Unit = { ip ->
        clipboard.setText(AnnotatedString(ip))
        Toast.makeText(context, "Αντιγράφηκε: $ip", Toast.LENGTH_SHORT).show()
    }

    val onlineIps = s.hosts.map { it.ip }.toSet()
    val offline = if (s.scanning) emptyList()
    else s.saved.values.filter { it.ip !in onlineIps }.sortedBy { ipSortKey(it.ip) }
    val newCount = s.hosts.count { s.isNew(it.ip) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Column {
                Text("Σαρωτής δικτύου", style = MaterialTheme.typography.headlineSmall)
                Text(
                    s.net?.let { "Αυτό το κινητό: ${it.ip}/${it.prefix}" } ?: "Δεν βρέθηκε σύνδεση Wi‑Fi",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = { if (s.scanning) vm.stopScan() else vm.startScan() },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (s.scanning) "Διακοπή" else "Σάρωση") }
                if (s.scanning) {
                    LinearProgressIndicator(
                        progress = { s.progress },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                }
                if (s.hosts.isNotEmpty()) {
                    val extra = if (newCount > 0) " · $newCount καινούριες" else ""
                    Text(
                        "${s.hosts.size} συσκευές σε σύνδεση$extra",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }
        }

        items(s.hosts, key = { "on-" + it.ip }) { host ->
            val kind = s.kindOf(host.ip)
            DeviceRow(
                emoji = kind.emoji,
                title = s.nameOf(host.ip),
                lines = listOfNotNull(
                    listOf(host.ip, kind.label).joinToString(" · "),
                    s.vendorOf(host.ip),
                    host.services.takeIf { it.isNotEmpty() }?.joinToString(" · "),
                    s.saved[host.ip]?.notes,
                ),
                trailing = when {
                    kind == DeviceKind.THIS -> null
                    host.latencyMs != null -> "${host.latencyMs} ms"
                    else -> "mDNS"
                },
                badge = if (s.isNew(host.ip)) "ΝΕΑ" else null,
                dimmed = false,
                onClick = { vm.openHost(host.ip) },
                onLongClick = { copy(host.ip) },
            )
        }

        if (offline.isNotEmpty()) {
            item {
                Text(
                    if (s.hasScanned) "Εκτός σύνδεσης (${offline.size})"
                    else "Γνωστές συσκευές (${offline.size}) · πάτα Σάρωση",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
            items(offline, key = { "off-" + it.ip }) { dev ->
                val kind = s.kindOf(dev.ip)
                DeviceRow(
                    emoji = kind.emoji,
                    title = s.nameOf(dev.ip),
                    lines = listOfNotNull("${dev.ip} · τελευταία φορά ${formatTime(dev.lastSeen)}", dev.notes),
                    trailing = null,
                    badge = null,
                    dimmed = true,
                    onClick = { vm.openHost(dev.ip) },
                    onLongClick = { copy(dev.ip) },
                )
            }
        }

        if (s.hosts.isEmpty() && offline.isEmpty()) {
            item {
                Text(
                    "Πάτα Σάρωση για να δεις ποιες συσκευές είναι στο Wi‑Fi σου.\nΠάτημα σε συσκευή: λεπτομέρειες · Παρατεταμένο πάτημα: αντιγραφή IP.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 24.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DeviceRow(
    emoji: String,
    title: String,
    lines: List<String>,
    trailing: String?,
    badge: String?,
    dimmed: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Card(
        Modifier
            .fillMaxWidth()
            .alpha(if (dimmed) 0.55f else 1f)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(emoji, fontSize = 28.sp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    badge?.let {
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            color = Color(0xFF2E7D32),
                            contentColor = Color.White,
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                it,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                lines.forEach {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            trailing?.let {
                Spacer(Modifier.width(8.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

fun formatTime(millis: Long): String =
    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
        .format(java.util.Date(millis))
