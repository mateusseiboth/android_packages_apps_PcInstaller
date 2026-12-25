package org.lineageos.pcinstaller

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.UserManager
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.lineageos.pcinstaller.core.CatalogEntry
import org.lineageos.pcinstaller.core.DaemonResult
import org.lineageos.pcinstaller.core.Updates

/**
 * Looks for a system update every 3 hours on an installed system and tells the person. The notice comes back at each
 * check until the person installs the update or taps "Don't remind me again", which keeps it away until the next
 * version (owner, 2026-12-25). It reads the same online list and the same rules as the System updates screen
 * (OnlineUpdates.fetchCatalog, Updates.findOffer).
 */
object AutoUpdateCheck {
    /** The id of the periodic job; scheduling it again with the same id replaces it. */
    const val JOB_ID = 0x7042
    private const val CHANNEL = "system_updates"
    private const val NOTIFICATION_ID = 2
    private const val PREFS = "auto_update"
    private const val KEY_DISMISSED = "dismissed_build"
    private const val EXTRA_BUILD = "build"
    private val PERIOD_MS = TimeUnit.HOURS.toMillis(3)

    /** Called at each user's boot and when the app opens; never in the live session or for the headless system user. */
    fun schedule(context: Context) {
        if (LauncherEntry.isLiveSession() || !isPersonsUser(context)) return
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (scheduler.getPendingJob(JOB_ID) != null) return
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, AutoUpdateJob::class.java))
            .setPeriodic(PERIOD_MS)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .build()
        scheduler.schedule(job)
    }

    /** With a headless system user (HSUM) user 0 boots too, but no one sees it: the person is a later user. */
    private fun isPersonsUser(context: Context): Boolean =
        !(UserManager.isHeadlessSystemUserMode() && context.getSystemService(UserManager::class.java).isSystemUser)

    /** Blocks (network): call it off the main thread. True when the list was read. */
    fun check(context: Context): Boolean {
        val result = OnlineUpdates.fetchCatalog()
        if (result !is DaemonResult.Ok) return false
        val update = Updates.findOffer(result.value, RunningSystem.read(), emptyList()).update
        if (update != null && update.build != readDismissed(context)) postNotification(context, update)
        return true
    }

    private fun postNotification(context: Context, update: CatalogEntry) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.auto_update_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val text = context.getString(R.string.auto_update_body, update.version)
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(context.getString(R.string.auto_update_title))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .addAction(
                Notification.Action.Builder(null, context.getString(R.string.auto_update_dismiss),
                    buildDismissIntent(context, update.build)).build(),
            )
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    private fun buildDismissIntent(context: Context, build: String): PendingIntent =
        PendingIntent.getBroadcast(
            context, 0, Intent(context, OnDismiss::class.java).putExtra(EXTRA_BUILD, build),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun readDismissed(context: Context): String = prefs(context).getString(KEY_DISMISSED, "").orEmpty()

    /** "Don't remind me again": this version stays quiet, the next one is announced. */
    class OnDismiss : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val build = intent.getStringExtra(EXTRA_BUILD) ?: return
            prefs(context).edit().putString(KEY_DISMISSED, build).apply()
            context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** The periodic check: the network work runs on its own thread and the job ends when it finishes. */
class AutoUpdateJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        thread {
            runCatching { AutoUpdateCheck.check(this) }
            // A list that could not be read is tried again by the next period, so no reschedule is asked.
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = false
}
