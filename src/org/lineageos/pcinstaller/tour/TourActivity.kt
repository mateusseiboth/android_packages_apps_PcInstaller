package org.lineageos.pcinstaller.tour

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import org.lineageos.pcinstaller.MainActivity
import org.lineageos.pcinstaller.R
import org.lineageos.pcinstaller.syncCaptionAppearance
import org.lineageos.pcinstaller.ui.PcInstallerTheme

/** The live session's welcome tour (README, "Welcome tour"). On only in the live session (LauncherEntry). */
class TourActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val actions = TourActions(onInstall = ::openInstaller, onKeepLive = ::keepTrying, onClose = ::finish)
        setContent { PcInstallerTheme { TourApp(actions) } }
    }

    /** The installer opens in its own task (an open installer comes to the front) and the tour closes. */
    private fun openInstaller() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    private fun keepTrying() {
        Toast.makeText(applicationContext, R.string.tour_kept_live, Toast.LENGTH_LONG).show()
        finish()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        syncCaptionAppearance(newConfig)
    }
}
