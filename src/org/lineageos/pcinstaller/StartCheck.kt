package org.lineageos.pcinstaller

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemProperties
import kotlin.concurrent.thread
import org.lineageos.pcinstaller.core.DaemonResult
import org.lineageos.pcinstaller.core.StartChoice

/**
 * The start check (pc-installd's grubcfg.h): when the new system of an update did not finish starting twice, GRUB
 * starts the previous system by itself with androidboot.pc.fallback=2. A notification says so and lets the person
 * restart into the update again or keep the system that started. Until they pick, it comes back on every start.
 */
object StartCheck {
    private const val CHANNEL = "start_check"
    private const val NOTIFICATION_ID = 1
    private const val EXTRA_CHOICE = "choice"

    /** What each choice does once pc-installd has saved it. */
    private val AFTER_CHOICE: Map<StartChoice, (Context) -> Unit> = mapOf(
        StartChoice.RETRY to { context -> context.getSystemService(PowerManager::class.java).reboot(null) },
        StartChoice.KEEP to { _ -> },
    )

    private val ACTION_TITLES = mapOf(
        StartChoice.RETRY to R.string.start_check_retry,
        StartChoice.KEEP to R.string.start_check_keep,
    )

    fun isFallback(): Boolean = StartChoice.isFallback(SystemProperties.get("ro.boot.pc.fallback"))

    private fun post(context: Context, body: Int) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.start_check_channel), NotificationManager.IMPORTANCE_HIGH),
        )
        val builder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(context.getString(R.string.start_check_title))
            .setContentText(context.getString(body))
            .setStyle(Notification.BigTextStyle().bigText(context.getString(body)))
            .setOngoing(true)
        ACTION_TITLES.forEach { (choice, title) ->
            builder.addAction(Notification.Action.Builder(null, context.getString(title), buildChoiceIntent(context, choice)).build())
        }
        manager.notify(NOTIFICATION_ID, builder.build())
    }

    private fun buildChoiceIntent(context: Context, choice: StartChoice): PendingIntent {
        val intent = Intent(context, OnChoice::class.java).putExtra(EXTRA_CHOICE, choice.wire)
        return PendingIntent.getBroadcast(context, choice.ordinal, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun applyChoice(context: Context, choice: StartChoice) {
        val result = DaemonConnection.withClient { it.setStartChoice(choice) }
        if (result !is DaemonResult.Ok) return post(context, R.string.start_check_failed)
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        AFTER_CHOICE.getValue(choice)(context)
    }

    class OnBoot : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_BOOT_COMPLETED || !isFallback()) return
            post(context, R.string.start_check_body)
        }
    }

    /** pc-installd mounts the disks: off the main thread. */
    class OnChoice : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val choice = StartChoice.fromWire(intent.getStringExtra(EXTRA_CHOICE)) ?: return
            val pending = goAsync()
            thread {
                try {
                    applyChoice(context, choice)
                } finally {
                    pending.finish()
                }
            }
        }
    }
}
