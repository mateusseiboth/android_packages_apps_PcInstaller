package org.lineageos.pcinstaller.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.lineageos.pcinstaller.R
import org.lineageos.pcinstaller.core.DownloadPhase
import org.lineageos.pcinstaller.core.FlowState
import org.lineageos.pcinstaller.core.InstallStep
import org.lineageos.pcinstaller.core.Task

private val TASK_TITLES = mapOf(
    Task.INSTALL to R.string.installing_title,
    Task.UPDATE to R.string.updating_title,
    Task.REMOVE to R.string.removing_title,
    Task.APPLY_UPDATE to R.string.updating_title,
    Task.APPLY_PATCH to R.string.applying_patch_title,
    Task.REMOVE_PATCH to R.string.removing_patch_title,
    Task.APPLY_ADDON to R.string.applying_addon_title,
    Task.REMOVE_ADDON to R.string.removing_addon_title,
    Task.FORMAT_DISK to R.string.formatting_title,
    Task.CREATE_ESP to R.string.esp_progress_title,
)

/** Only the installs and updates from a USB drive need the drive to stay in. Downloads: DownloadingScreen. */
private val TASK_BODIES = mapOf(
    Task.INSTALL to R.string.installing_body,
    Task.UPDATE to R.string.installing_body,
    Task.REMOVE to R.string.installing_body,
    Task.APPLY_UPDATE to R.string.package_progress_body,
    Task.APPLY_PATCH to R.string.package_progress_body,
    Task.REMOVE_PATCH to R.string.package_progress_body,
    Task.APPLY_ADDON to R.string.package_progress_body,
    Task.REMOVE_ADDON to R.string.package_progress_body,
    Task.FORMAT_DISK to R.string.disk_task_body,
    Task.CREATE_ESP to R.string.disk_task_body,
)

/** The tasks with a list of steps to tick off. */
private val STEP_LISTS = mapOf(
    Task.INSTALL to listOf(InstallStep.PREPARE, InstallStep.KERNEL, InstallStep.SYSTEM, InstallStep.DATA, InstallStep.BOOT),
    Task.UPDATE to listOf(InstallStep.PREPARE, InstallStep.KERNEL, InstallStep.SYSTEM, InstallStep.BOOT),
)

/** What is being done, its percent and a bar, in one card. */
@Composable
private fun ProgressCard(label: String, percent: Int, fraction: Float, detail: String? = null, content: @Composable () -> Unit = {}) {
    ContentCard {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("$percent%", style = MaterialTheme.typography.displayMedium.tabular(), fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
            ProgressBar(fraction)
            Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            detail?.let { Hint(it) }
            content()
        }
    }
}

@Composable
fun InstallingScreen(state: FlowState, actions: Actions) {
    if (state.task == Task.DOWNLOAD) return DownloadingScreen(state, actions)
    Page(
        icon = Icons.Rounded.Downloading,
        title = stringResource(TASK_TITLES.getValue(state.task)),
        body = stringResource(TASK_BODIES.getValue(state.task)),
    ) {
        ProgressCard(stringResource(Texts.step(state.step)), state.percent, state.percent / 100f)
        STEP_LISTS[state.task]?.let { steps -> ContentCard(title = stringResource(R.string.steps_title)) { StepList(steps, state.step) } }
    }
}

/** Received and total size, speed and time left, with a bar that moves by fractions; Cancel keeps the part. */
@Composable
private fun DownloadingScreen(state: FlowState, actions: Actions) {
    val context = LocalContext.current
    val progress = state.download
    Page(
        icon = Icons.Rounded.Downloading,
        title = stringResource(R.string.downloading_title),
        body = stringResource(R.string.downloading_body),
    ) {
        ProgressCard(
            stringResource(Texts.downloadPhase(progress?.phase ?: DownloadPhase.CONNECTING)),
            state.percent,
            progress?.fraction ?: 0f,
            progress?.let { Texts.downloadDetails(context, it) },
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                SecondaryButton(stringResource(R.string.cancel), onClick = actions.cancelDownload)
            }
        }
    }
}
