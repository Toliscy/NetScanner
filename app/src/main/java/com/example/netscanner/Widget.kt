package com.example.netscanner

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.Button
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle

/** Τα στοιχεία που δείχνει το widget, από την τελευταία σάρωση. */
data class WidgetSummary(val time: Long, val count: Int, val newCount: Int, val scanning: Boolean = false)

object WidgetState {
    private fun prefs(c: Context) = c.getSharedPreferences("widget", Context.MODE_PRIVATE)

    fun save(context: Context, s: WidgetSummary) {
        prefs(context).edit()
            .putLong("time", s.time).putInt("count", s.count).putInt("new", s.newCount)
            .putBoolean("scanning", s.scanning)
            .apply()
    }

    fun setScanning(context: Context, scanning: Boolean) {
        prefs(context).edit().putBoolean("scanning", scanning).apply()
    }

    fun load(context: Context): WidgetSummary? {
        val p = prefs(context)
        if (!p.contains("time")) return if (p.getBoolean("scanning", false)) WidgetSummary(0, 0, 0, true) else null
        return WidgetSummary(p.getLong("time", 0), p.getInt("count", 0), p.getInt("new", 0), p.getBoolean("scanning", false))
    }
}

class NetWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val summary = WidgetState.load(context)
        provideContent {
            GlanceTheme { WidgetContent(summary) }
        }
    }
}

@Composable
private fun WidgetContent(s: WidgetSummary?) {
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(GlanceTheme.colors.widgetBackground)
            .cornerRadius(16.dp)
            .padding(12.dp)
            .clickable(actionStartActivity<MainActivity>()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "📡 NetScanner",
            style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium, color = GlanceTheme.colors.onSurface),
        )
        Spacer(GlanceModifier.height(4.dp))
        Text(
            when {
                s == null || s.time == 0L -> "—"
                else -> "${s.count} συσκευές"
            },
            style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, color = GlanceTheme.colors.onSurface),
        )
        if (s != null && s.newCount > 0) {
            Text(
                if (s.newCount == 1) "1 νέα!" else "${s.newCount} νέες!",
                style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = GlanceTheme.colors.error),
            )
        }
        Text(
            when {
                s?.scanning == true -> "Σάρωση…"
                s == null || s.time == 0L -> "Δεν έγινε σάρωση"
                else -> "στις " + java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
                    .format(java.util.Date(s.time))
            },
            style = TextStyle(fontSize = 12.sp, color = GlanceTheme.colors.onSurfaceVariant),
        )
        Spacer(GlanceModifier.height(6.dp))
        Button(text = "Σάρωση", onClick = actionRunCallback<ScanNowAction>())
    }
}

class ScanNowAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        WidgetState.setScanning(context, true)
        NetWidget().update(context, glanceId)
        BackgroundScan.scanNow(context)
    }
}

class NetWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = NetWidget()
}
