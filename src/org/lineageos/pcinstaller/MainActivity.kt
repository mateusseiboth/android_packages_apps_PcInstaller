package org.lineageos.pcinstaller

import android.app.ActivityManager
import android.content.res.Configuration
import android.os.Bundle
import android.os.PowerManager
import android.view.WindowInsetsController
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModelProvider
import org.lineageos.pcinstaller.core.Screen
import org.lineageos.pcinstaller.ui.InstallerApp
import org.lineageos.pcinstaller.ui.PcInstallerTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LauncherEntry.choose(this)
        val isLive = LauncherEntry.isLiveSession()
        val viewModel = ViewModelProvider(this)[InstallerViewModel::class.java]
        if (!isLive) nameAsUpdates()
        startUpdates(viewModel, isLive)
        setContent {
            PcInstallerTheme {
                InstallerApp(viewModel, isLive, onReboot = ::reboot, onClose = ::finish)
            }
        }
    }

    /** The window and the recent apps say "System updates", not the app's install name. */
    private fun nameAsUpdates() {
        val name = getString(R.string.updates_name)
        title = name
        setTaskDescription(ActivityManager.TaskDescription.Builder().setLabel(name).build())
    }

    /** An installed system opens straight on its updates; the live session waits on the welcome page. */
    private fun startUpdates(viewModel: InstallerViewModel, isLive: Boolean) {
        if (isLive || viewModel.state.value.screen != Screen.WELCOME) return
        viewModel.start()
    }

    private fun reboot() = getSystemService(PowerManager::class.java).reboot(null)

    // These activities declare uiMode in configChanges, so a theme switch does not recreate them and the
    // caption the shell draws (it reads the window's light/dark system bars appearance, set once from
    // the theme at creation) would keep the old color. Update it by hand on a live switch.
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val isNight = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val light = WindowInsetsController.APPEARANCE_LIGHT_CAPTION_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (isNight) 0 else light, light)
    }
}
