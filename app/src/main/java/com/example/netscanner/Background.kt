package com.example.netscanner

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.glance.appwidget.updateAll
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Ρυθμίσεις της αυτόματης σάρωσης. */
class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var backgroundScan: Boolean
        get() = prefs.getBoolean("bg", false)
        set(v) = prefs.edit().putBoolean("bg", v).apply()

    var intervalMin: Int
        get() = prefs.getInt("interval", 30)
        set(v) = prefs.edit().putInt("interval", v).apply()

    var notifyNew: Boolean
        get() = prefs.getBoolean("notify", true)
        set(v) = prefs.edit().putBoolean("notify", v).apply()

    /** Πόσο μπορεί να "λείψει" μια συσκευή χωρίς να θεωρηθεί ότι έφυγε (π.χ. κινητό σε ύπνο). */
    val presenceGapMs: Long
        get() = (if (backgroundScan) intervalMin * 5L / 2 else 30L).coerceAtLeast(30) * 60_000
}

object BackgroundScan {
    private const val PERIODIC = "bg-scan"
    private const val NOW = "scan-now"

    /** Ενεργοποιεί ή σταματά την περιοδική σάρωση ανάλογα με τις ρυθμίσεις. */
    fun apply(context: Context) {
        val settings = AppSettings(context)
        val wm = WorkManager.getInstance(context)
        if (!settings.backgroundScan) {
            wm.cancelUniqueWork(PERIODIC)
            return
        }
        val request = PeriodicWorkRequestBuilder<ScanWorker>(settings.intervalMin.toLong(), TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
            .build()
        wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /** Μία σάρωση τώρα, στο παρασκήνιο (π.χ. από το widget). */
    fun scanNow(context: Context) {
        WorkManager.getInstance(context)
            .enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<ScanWorker>().build())
    }
}

class ScanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val net = Scanner.currentNetwork(ctx)
        if (net == null) {
            WidgetState.setScanning(ctx, false)
            NetWidget().updateAll(ctx)
            return Result.success()
        }
        VendorDb.load(ctx)
        val hosts = ScanEngine.fullScan(ctx, net)
        if (!ScanEngine.stillOn(ctx, net)) {           // άλλαξε δίκτυο στη μέση: δεν κρατάμε τίποτα
            WidgetState.setScanning(ctx, false)
            NetWidget().updateAll(ctx)
            return Result.success()
        }
        val result = ScanEngine.record(ctx, net, hosts, readRouterMac(ctx))
        if (AppSettings(ctx).notifyNew && result.newHosts.isNotEmpty()) {
            Notifier.notifyNewDevices(ctx, result.newHosts.map { ScanEngine.label(it) })
        }
        NetWidget().updateAll(ctx)
        return Result.success()
    }
}

object Notifier {
    private const val CHANNEL = "new_devices"

    fun canNotify(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Νέες συσκευές", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Όταν μπαίνει στο Wi‑Fi σου συσκευή που δεν έχει ξαναφανεί"
                }
            )
        }
    }

    fun notifyNewDevices(context: Context, names: List<String>) {
        if (!canNotify(context) || names.isEmpty()) return
        ensureChannel(context)
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val title = if (names.size == 1) "Νέα συσκευή στο Wi‑Fi σου" else "${names.size} νέες συσκευές στο Wi‑Fi σου"
        val text = names.joinToString(", ")
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_wifi)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(names.joinToString("\n")))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(System.currentTimeMillis().toInt(), notification)
        } catch (_: SecurityException) { }
    }
}
