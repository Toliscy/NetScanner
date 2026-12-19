package com.example.netscanner

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private const val DAY_MS = 24L * 60 * 60 * 1000

private fun timeOf(ms: Long): String =
    java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(ms))

/** "στις 14:10" για σήμερα, αλλιώς ημερομηνία και ώρα. */
private fun whenText(ms: Long): String {
    val today = java.util.Calendar.getInstance().apply {
        set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
    }.timeInMillis
    return if (ms >= today) "στις ${timeOf(ms)}" else formatTime(ms)
}

private fun agoText(ms: Long): String {
    val min = (System.currentTimeMillis() - ms) / 60_000
    return when {
        min < 1 -> "μόλις τώρα"
        min < 60 -> "πριν $min λεπ."
        min < 24 * 60 -> "πριν ${min / 60} ώρ."
        else -> "πριν ${min / (24 * 60)} μέρ."
    }
}

@Composable
fun HomeScreen(s: UiState, vm: ScanViewModel, openDevice: (String) -> Unit) {
    val p = s.presence
    val tracked = s.saved.values.filter { it.tracked }.sortedBy { s.nameOf(it.ip).lowercase() }
    val suggestions = if (tracked.isNotEmpty()) emptyList() else s.saved.values
        .filter { s.kindOf(it.ip) in setOf(DeviceKind.PHONE, DeviceKind.APPLE) || (it.mac?.let(VendorDb::isRandom) == true) }
        .filter { s.kindOf(it.ip) != DeviceKind.THIS && s.kindOf(it.ip) != DeviceKind.ROUTER }
        .sortedBy { ipSortKey(it.ip) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Column {
                Text("Ποιος είναι σπίτι", style = MaterialTheme.typography.headlineSmall)
                Text(
                    if (p.lastScan == 0L) "Δεν έχει γίνει ακόμα σάρωση σε αυτό το δίκτυο."
                    else "Τελευταία σάρωση ${agoText(p.lastScan)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!s.bgScan) {
                    Spacer(Modifier.height(8.dp))
                    Card(Modifier.fillMaxWidth()) {
                        Text(
                            "💡 Για να ενημερώνεται μόνο του, άνοιξε την «Αυτόματη σάρωση» στα Εργαλεία. Αλλιώς ενημερώνεται μόνο όταν πατάς Σάρωση.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
            }
        }

        if (tracked.isEmpty()) {
            item {
                Text(
                    "Διάλεξε ποιες συσκευές θα παρακολουθείς — συνήθως τα κινητά της οικογένειας. " +
                        "Άνοιξε μια συσκευή και ενεργοποίησε «Παρακολούθηση στο Σπίτι».",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (suggestions.isNotEmpty()) {
                item { Text("Προτάσεις", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
                items(suggestions, key = { "sug-" + it.ip }) { dev ->
                    Card(Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(s.kindOf(dev.ip).emoji, fontSize = 24.sp)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(s.nameOf(dev.ip), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(dev.ip, style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(onClick = { vm.setTracked(dev.ip, true) }) { Text("+ Παρακολούθηση") }
                        }
                    }
                }
            }
        }

        items(tracked, key = { "tr-" + it.ip }) { dev ->
            val intervals = p.intervals[dev.ip].orEmpty()
            val home = dev.ip in p.lastIps
            val status = when {
                p.lastScan == 0L -> "Δεν υπάρχουν στοιχεία ακόμα"
                home -> "🟢 Σπίτι" + (intervals.lastOrNull()?.let { " από ${whenText(it.first)}" } ?: "")
                intervals.isNotEmpty() -> "⚪ Έφυγε · τελευταία φορά ${whenText(intervals.last().second)}"
                else -> "⚪ Δεν έχει φανεί τις τελευταίες 7 μέρες"
            }
            Card(Modifier.fillMaxWidth().clickable { openDevice(dev.ip) }) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(s.kindOf(dev.ip).emoji, fontSize = 24.sp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(s.nameOf(dev.ip), style = MaterialTheme.typography.titleMedium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(status, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Timeline24h(intervals)
                }
            }
        }

        if (tracked.isNotEmpty()) {
            item {
                Text(
                    "Τα κινητά σε ύπνο μερικές φορές δεν απαντούν, οπότε μπορεί να φαίνονται για λίγο «εκτός» ενώ είναι σπίτι.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

/** Μπάρα με τις τελευταίες 24 ώρες: τα χρωματιστά κομμάτια είναι όσο ήταν συνδεδεμένη η συσκευή. */
@Composable
private fun Timeline24h(intervals: List<Pair<Long, Long>>) {
    val now = System.currentTimeMillis()
    val from = now - DAY_MS
    val track = MaterialTheme.colorScheme.surfaceVariant
    val fill = MaterialTheme.colorScheme.primary
    Column {
        Canvas(Modifier.fillMaxWidth().height(14.dp)) {
            val r = CornerRadius(size.height / 2, size.height / 2)
            drawRoundRect(track, cornerRadius = r)
            val minW = 3.dp.toPx()
            intervals.filter { it.second >= from }.forEach { (start, end) ->
                val x0 = ((start.coerceAtLeast(from) - from).toFloat() / DAY_MS) * size.width
                val x1 = ((end - from).toFloat() / DAY_MS) * size.width
                val w = (x1 - x0).coerceAtLeast(minW)
                drawRoundRect(fill, topLeft = Offset(x0.coerceAtMost(size.width - w), 0f), size = Size(w, size.height), cornerRadius = r)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("−24ω", "−18ω", "−12ω", "−6ω", "τώρα").forEach {
                Text(it, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
