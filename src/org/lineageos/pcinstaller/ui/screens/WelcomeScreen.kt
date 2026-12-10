package org.lineageos.pcinstaller.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import org.lineageos.pcinstaller.R

private class WelcomeTexts(val title: Int, val body: Int, val loading: Int)

/** The live session installs; an installed system opens on its updates. */
private val WELCOME_TEXTS = mapOf(
    true to WelcomeTexts(R.string.welcome_title, R.string.welcome_body, R.string.loading),
    false to WelcomeTexts(R.string.updates_name, R.string.updates_welcome_body, R.string.updates_loading),
)

@Composable
fun WelcomeScreen(actions: Actions, isLive: Boolean, loading: Boolean) {
    val texts = WELCOME_TEXTS.getValue(isLive)
    HeroPage(
        title = stringResource(texts.title),
        body = stringResource(texts.body),
        primary = PrimaryAction(stringResource(R.string.welcome_start), actions.start, isEnabled = !loading, icon = Icons.AutoMirrored.Rounded.ArrowForward),
        actions = {
            if (loading) BusyIndicator()
            if (loading) Text(stringResource(texts.loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
        },
    )
}
