package org.lineageos.pcinstaller.tour

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.UserManager

/**
 * The welcome tour opens by itself once, on the live session's first boot. The live session has no first start
 * setup (SetupWizard's LiveSession skips it and shows the home screen), so the tour waits only for the person's
 * user to finish booting and the launcher to come up: a job a few seconds after BOOT_COMPLETED opens it. A live
 * session in RAM starts with empty data every time, so it opens on every boot; a persistent stick keeps this
 * app's data and opens it only the first time.
 */
object LiveTour {
    private const val JOB_ID = 0x7041
    private const val PREFS = "live_tour"
    private const val KEY_SHOWN = "shown"

    /** BOOT_COMPLETED comes once the user is unlocked; the launcher it just started gets this long to draw. */
    private const val HOME_DELAY_MS = 4_000L

    /** Called at each user's boot in the live session. */
    fun scheduleFirstOpen(context: Context) {
        if (!isPersonsUser(context) || wasShown(context)) return
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, TourOpenJob::class.java))
            .setMinimumLatency(HOME_DELAY_MS)
            .setOverrideDeadline(HOME_DELAY_MS * 2)
            .build()
        context.getSystemService(JobScheduler::class.java).schedule(job)
    }

    /**
     * Opens the tour from the background. The app runs as the system uid (android.uid.system), which the
     * activity manager lets start activities without a visible window (BackgroundActivityStartController,
     * "Important callingUid"), so no extra permission is needed.
     */
    fun open(context: Context) {
        markShown(context)
        context.startActivity(Intent(context, TourActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** With a headless system user (HSUM) user 0 boots too, but no one sees it: the person is a later user. */
    private fun isPersonsUser(context: Context): Boolean =
        !(UserManager.isHeadlessSystemUserMode() && context.getSystemService(UserManager::class.java).isSystemUser)

    private fun wasShown(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOWN, false)

    private fun markShown(context: Context) = prefs(context).edit().putBoolean(KEY_SHOWN, true).apply()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** Opens the tour a few seconds after boot, without holding up the boot broadcast for the other apps. */
class TourOpenJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        LiveTour.open(this)
        return false
    }

    override fun onStopJob(params: JobParameters): Boolean = false
}
