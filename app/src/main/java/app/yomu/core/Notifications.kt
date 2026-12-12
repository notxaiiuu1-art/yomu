package app.yomu.core

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.app.Notification
import app.yomu.R
import app.yomu.Yomu
import app.yomu.ui.MainActivity

/** Download progress and "new chapters" notifications. Silently does nothing without permission. */
object Notifications {

    private const val CH_DOWNLOADS = "downloads"
    private const val CH_UPDATES = "updates"
    private const val ID_DOWNLOADS = 1
    private const val ID_UPDATES_BASE = 1000

    private val nm get() = Yomu.app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun createChannels(context: Context) {
        val m = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        m.createNotificationChannel(NotificationChannel(CH_DOWNLOADS, "Downloads", NotificationManager.IMPORTANCE_LOW))
        m.createNotificationChannel(NotificationChannel(CH_UPDATES, "Neue Kapitel", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun allowed() =
        Yomu.app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun openApp(extra: Intent.() -> Unit = {}): PendingIntent {
        val intent = Intent(Yomu.app, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            extra()
        }
        return PendingIntent.getActivity(
            Yomu.app,
            intent.hashCode(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    fun downloadProgress(title: String, text: String, progress: Float, queued: Int) {
        if (!allowed()) return
        val n = Notification.Builder(Yomu.app, CH_DOWNLOADS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(if (queued > 1) "$text · noch $queued" else text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(openApp())
            .apply {
                if (progress < 0f) setProgress(0, 0, true) else setProgress(100, (progress * 100).toInt(), false)
            }
            .build()
        runCatching { nm.notify(ID_DOWNLOADS, n) }
    }

    fun downloadsFinished(error: String?) {
        if (!allowed()) return
        if (error == null) {
            runCatching { nm.cancel(ID_DOWNLOADS) }
            return
        }
        val n = Notification.Builder(Yomu.app, CH_DOWNLOADS)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Download fehlgeschlagen")
            .setContentText(error)
            .setStyle(Notification.BigTextStyle().bigText(error))
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(ID_DOWNLOADS, n) }
    }

    /** One notification per comic with new chapters; tapping opens the comic. */
    fun newChapters(sourceId: Long, mangaUrl: String, title: String, chapterNames: List<String>) {
        if (!allowed() || chapterNames.isEmpty()) return
        val text = if (chapterNames.size == 1) chapterNames.first() else "${chapterNames.size} neue Kapitel"
        val n = Notification.Builder(Yomu.app, CH_UPDATES)
            .setSmallIcon(R.mipmap.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(chapterNames.take(8).joinToString("\n")))
            .setContentIntent(
                openApp {
                    putExtra(MainActivity.EXTRA_SOURCE, sourceId)
                    putExtra(MainActivity.EXTRA_URL, mangaUrl)
                    putExtra(MainActivity.EXTRA_TITLE, title)
                },
            )
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(ID_UPDATES_BASE + (("$sourceId|$mangaUrl").hashCode() and 0xFFFF), n) }
    }
}
