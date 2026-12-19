package com.example.netscanner

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private const val HISTORY = 60          // τελευταία 60 δευτερόλεπτα

private fun colorFor(rssi: Int): Color = when {
    rssi >= -67 -> Color(0xFF2E7D32)
    rssi >= -75 -> Color(0xFFF9A825)
    else -> Color(0xFFC62828)
}

@Composable
fun SignalScreen() {
    val context = LocalContext.current
    var signal by remember { mutableStateOf<WifiSignal?>(null) }
    val history = remember { mutableStateListOf<Int>() }

    // Διαβάζει το σήμα κάθε δευτερόλεπτο όσο είναι ανοιχτή η οθόνη.
    LaunchedEffect(Unit) {
        while (true) {
            val s = readWifiSignal(context)
            signal = s
            if (s != null) {
                history.add(s.rssi)
                if (history.size > HISTORY) history.removeAt(0)
            }
            delay(1_000)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Ισχύς σήματος Wi‑Fi", style = MaterialTheme.typography.headlineSmall)
        val s = signal
        if (s == null) {
            Text("Δεν είσαι συνδεδεμένος σε Wi‑Fi.")
        } else {
        Section(s.ssid ?: "Το Wi‑Fi σου") {
            Row(verticalAlignment = Alignment.Bottom) {
                Text("${s.rssi}", fontSize = 56.sp, fontWeight = FontWeight.Bold, color = colorFor(s.rssi))
                Text(" dBm", fontSize = 20.sp, modifier = Modifier.padding(bottom = 10.dp))
            }
            Text("${s.label} · ${s.quality}%", style = MaterialTheme.typography.titleMedium, color = colorFor(s.rssi))
            LinearProgressIndicator(
                progress = { s.quality / 100f },
                color = colorFor(s.rssi),
                modifier = Modifier.fillMaxWidth().height(10.dp),
            )
        }

        Section("Τελευταίο λεπτό") {
            SignalGraph(history)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("−60 δευτ.", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("τώρα", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Section("Σύνδεση") {
            SignalRow("Συχνότητα", s.band)
            SignalRow("Κανάλι", s.channel?.toString() ?: "—")
            SignalRow("Ταχύτητα σύνδεσης", if (s.linkMbps > 0) "${s.linkMbps} Mbps" else "—")
        }

        Text(
            "Περπάτα στο σπίτι κρατώντας ανοιχτή αυτή την οθόνη για να δεις πού πιάνει καλά. " +
                "Πάνω από −67 dBm είναι καλό για βίντεο και κλήσεις· κάτω από −80 θα έχεις κολλήματα.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (s.ssid == null) {
            Text(
                "Το όνομα του Wi‑Fi φαίνεται αν δώσεις άδεια τοποθεσίας (από το router στις Συσκευές).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        }
    }
}

@Composable
private fun SignalRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontWeight = FontWeight.Medium)
    }
}

/** Γράφημα dBm: πάνω −30 (άριστο), κάτω −100. Οι διακεκομμένες γραμμές είναι στα −67 και −80. */
@Composable
private fun SignalGraph(values: List<Int>) {
    val line = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    Canvas(Modifier.fillMaxWidth().height(140.dp)) {
        fun y(rssi: Int) = ((-30 - rssi.coerceIn(-100, -30)) / 70f) * size.height
        val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))
        listOf(-67, -80).forEach {
            drawLine(grid, Offset(0f, y(it)), Offset(size.width, y(it)), strokeWidth = 2f, pathEffect = dash)
        }
        if (values.size < 2) return@Canvas
        val step = size.width / (HISTORY - 1)
        val startX = size.width - step * (values.size - 1)
        val path = Path()
        values.forEachIndexed { i, v ->
            val x = startX + i * step
            if (i == 0) path.moveTo(x, y(v)) else path.lineTo(x, y(v))
        }
        drawPath(path, line, style = Stroke(width = 5f))
    }
}
