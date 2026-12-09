package org.lineageos.pcinstaller.ui

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.lineageos.pcinstaller.InstallerViewModel
import org.lineageos.pcinstaller.core.FlowState
import org.lineageos.pcinstaller.core.Screen

private val BACKABLE = setOf(
    Screen.PARTITIONS, Screen.FORMS, Screen.SUMMARY, Screen.FAILED, Screen.UPDATE_FOUND, Screen.PACKAGE, Screen.BOOT_MENU,
)

/** Update and patch files are .tar files, add-ons .zip files; that document providers may report under any type. */
private val PACKAGE_TYPES = arrayOf("*/*")

@Composable
private fun ScreenContent(screen: Screen, state: FlowState, busy: Boolean, isLive: Boolean, actions: Actions) =
    when (screen) {
        Screen.WELCOME -> WelcomeScreen(actions, isLive, loading = false)
        Screen.LOADING -> WelcomeScreen(actions, isLive, loading = true)
        Screen.PARTITIONS -> PartitionsScreen(state, busy, actions)
        Screen.FORMS -> FormsScreen(state, busy, actions)
        Screen.SUMMARY -> SummaryScreen(state, busy, actions)
        Screen.INSTALLING -> InstallingScreen(state, actions)
        Screen.DONE, Screen.REMOVED -> DoneScreen(state, busy, actions)
        Screen.FAILED -> FailedScreen(state, actions)
        Screen.UPDATE_HOME -> UpdateHomeScreen(state, busy, actions)
        Screen.UPDATE_FOUND -> UpdateFoundScreen(state, busy, actions)
        Screen.PACKAGE -> PackageScreen(state, busy, actions)
        Screen.BOOT_MENU -> BootMenuScreen(state, busy, actions)
    }

/** Each command reopens the file, so every descriptor pc-installd gets starts at the beginning. */
private fun openerOf(resolver: ContentResolver, uri: Uri) = { resolver.openFileDescriptor(uri, "r") }

@Composable
fun InstallerApp(viewModel: InstallerViewModel, isLive: Boolean, onReboot: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val resolver = LocalContext.current.applicationContext.contentResolver
    // Regional preferences add "-u-" extensions ("es-MX-u-fw-sun-ms-metric-mu-celsius"); the boot screen
    // only reads the language, and pc-installd refuses long tags.
    val locale = LocalConfiguration.current.locales[0].stripExtensions().toLanguageTag()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.readPackage(openerOf(resolver, it)) }
    }
    val actions = Actions(
        start = viewModel::start,
        back = viewModel::back,
        choosePartition = viewModel::choosePartition,
        chooseSystem = viewModel::chooseSystem,
        chooseData = viewModel::chooseData,
        chooseDataSize = viewModel::chooseDataSize,
        chooseEncrypt = viewModel::chooseEncrypt,
        review = viewModel::review,
        install = viewModel::install,
        reboot = onReboot,
        findUpdate = viewModel::findUpdate,
        askUninstall = viewModel::askUninstall,
        cancelUninstall = viewModel::cancelUninstall,
        uninstall = viewModel::uninstall,
        prepareKey = viewModel::prepareKey,
        pickPackage = { picker.launch(PACKAGE_TYPES) },
        applyPackage = { viewModel.applyPackage(locale) },
        askRemovePatch = viewModel::askRemovePatch,
        cancelRemovePatch = viewModel::cancelRemovePatch,
        removePatch = viewModel::removePatch,
        askRemoveAddon = viewModel::askRemoveAddon,
        cancelRemoveAddon = viewModel::cancelRemoveAddon,
        removeAddon = viewModel::removeAddon,
        checkForUpdates = viewModel::checkForUpdates,
        download = viewModel::download,
        cancelDownload = viewModel::cancelDownload,
        openBootMenu = viewModel::openBootMenu,
        chooseBootDefault = viewModel::chooseBootDefault,
        chooseBootTimeout = viewModel::chooseBootTimeout,
        hideBootEntry = viewModel::hideBootEntry,
        setBootMenuHidden = viewModel::setBootMenuHidden,
        setBootRemember = viewModel::setBootRemember,
        setBootTextSize = viewModel::setBootTextSize,
        setBootTheme = viewModel::setBootTheme,
        setBootOptions = viewModel::setBootOptions,
        setBootEntry = viewModel::setBootEntry,
        addBootCopy = viewModel::addBootCopy,
        removeBootCopy = viewModel::removeBootCopy,
        moveBootEntry = viewModel::moveBootEntry,
        askRemoveInstall = viewModel::askRemoveInstall,
        cancelRemoveInstall = viewModel::cancelRemoveInstall,
        removeInstall = viewModel::removeInstall,
        askDropPrevious = viewModel::askDropPrevious,
        cancelDropPrevious = viewModel::cancelDropPrevious,
        dropPreviousAndApply = { viewModel.dropPreviousAndApply(locale) },
        askReinstallLoaders = viewModel::askReinstallLoaders,
        cancelReinstallLoaders = viewModel::cancelReinstallLoaders,
        reinstallLoaders = viewModel::reinstallLoaders,
    )
    BackHandler(enabled = state.screen in BACKABLE) { viewModel.back() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        AnimatedContent(
            targetState = state.screen,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "screen",
        ) { screen ->
            ScreenContent(screen, state, busy, isLive, actions)
        }
    }
}
