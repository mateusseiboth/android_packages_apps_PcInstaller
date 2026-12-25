package org.lineageos.pcinstaller

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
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
 * Looks for a system update every 3 hours on an installed system and tells the person once per version. It reads the
 * same online list and the same rules as the System updates screen (OnlineUpdates.fetchCatalog, Updates.findOffer).
 */
object AutoUpdateCheck {
    /** The id of the periodic job; scheduling it again with the same id replaces it. */
    const val JOB_ID = 0x7042
    private const val CHANNEL = "system_updates"
    private const val NOTIFICATION_ID = 2
    private const val PREFS = "auto_update"
    private const val KEY_NOTIFIED = "notified_build"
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
        val catalog = (OnlineUpdates.fetchCatalog() as? DaemonResult.Ok)?.value ?: return false
        val update = Updates.findOffer(catalog, RunningSystem.read(), emptyList()).update
        if (update != null && update.build != readNotified(context)) postNotification(context, update)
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
            .build()
        manager.notify(NOTIFICATION_ID, notification)
        saveNotified(context, update.build)
    }

    private fun readNotified(context: Context): String = prefs(context).getString(KEY_NOTIFIED, "").orEmpty()

    private fun saveNotified(context: Context, build: String) = prefs(context).edit().putString(KEY_NOTIFIED, build).apply()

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
