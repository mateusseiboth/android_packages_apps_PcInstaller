package org.lineageos.pcinstaller

import android.app.Activity
import android.content.res.Configuration
import android.view.WindowInsetsController

private const val LIGHT_BARS = WindowInsetsController.APPEARANCE_LIGHT_CAPTION_BARS or
    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS

/**
 * The activities declare uiMode in configChanges, so a theme switch does not recreate them and the caption the
 * shell draws (it reads the window's light/dark system bars appearance, set once from the theme at creation)
 * would keep the old color. Call this from onConfigurationChanged to follow a live switch.
 */
fun Activity.syncCaptionAppearance(config: Configuration) {
    val isNight = config.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    window.insetsController?.setSystemBarsAppearance(LIGHT_BARS.takeUnless { isNight } ?: 0, LIGHT_BARS)
}
