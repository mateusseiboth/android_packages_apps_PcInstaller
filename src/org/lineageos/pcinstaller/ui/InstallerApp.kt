package org.lineageos.pcinstaller.ui

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.lineageos.pcinstaller.InstallerViewModel
import org.lineageos.pcinstaller.core.FlowState
import org.lineageos.pcinstaller.core.Screen
import org.lineageos.pcinstaller.core.Task

private val BACKABLE = setOf(
    Screen.PARTITIONS, Screen.FORMS, Screen.SUMMARY, Screen.FAILED, Screen.UPDATE_FOUND, Screen.PACKAGE, Screen.BOOT_MENU,
)

/** Update and patch files are .tar files, add-ons .zip files; that document providers may report under any type. */
private val PACKAGE_TYPES = arrayOf("*/*")

/** The Disks app, when this system has it. */
private const val DISKS_PACKAGE = "org.lineageos.pcdisks"

/** The step of the rail each screen belongs to; the progress screens ask the task (see [stepOf]). */
private val SCREEN_STEPS = mapOf(
    Screen.WELCOME to 0, Screen.LOADING to 0, Screen.PARTITIONS to 1, Screen.FORMS to 2, Screen.SUMMARY to 3,
)

/** Formatting a disk and creating its boot partition happen on the disk step; installing is the last one. */
private val TASK_STEPS = mapOf(
    Task.INSTALL to 4, Task.UPDATE to 4, Task.DOWNLOAD_GOOGLE_APPS to 4, Task.FORMAT_DISK to 1, Task.CREATE_ESP to 1, Task.CREATE_PARTITION to 1,
)

/** Where the screens are going: steps only grow, so a screen further along slides in from the right. */
private val SCREEN_ORDER = mapOf(
    Screen.WELCOME to 0, Screen.LOADING to 0, Screen.PARTITIONS to 1, Screen.FORMS to 2, Screen.SUMMARY to 3,
    Screen.INSTALLING to 4, Screen.DONE to 5, Screen.REMOVED to 5, Screen.FAILED to 5,
    Screen.UPDATE_HOME to 1, Screen.UPDATE_FOUND to 2, Screen.PACKAGE to 2, Screen.BOOT_MENU to 2,
)

/** The rail's current step, or null where the page has none: only the live session installs. */
private fun stepOf(state: FlowState, isLive: Boolean): Int? {
    if (!isLive) return null
    val isInstallDone = state.screen == Screen.DONE && state.task in setOf(Task.INSTALL, Task.UPDATE)
    return SCREEN_STEPS[state.screen]
        ?: TASK_STEPS[state.task].takeIf { state.screen == Screen.INSTALLING }
        ?: STEP_COUNT.takeIf { isInstallDone }
}

@Composable
private fun ScreenContent(screen: Screen, state: FlowState, busy: Boolean, isLive: Boolean, actions: Actions) =
    when (screen) {
        Screen.WELCOME -> WelcomeScreen(actions, isLive, loading = false)
        Screen.LOADING -> WelcomeScreen(actions, isLive, loading = true)
        Screen.PARTITIONS -> PartitionsScreen(state, busy, actions)
        Screen.FORMS -> FormsScreen(state, busy, isLive, actions)
        Screen.SUMMARY -> SummaryScreen(state, busy, isLive, actions)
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

/** The Disks app's launcher intent, or null when it is not installed. */
private fun openDisksOf(context: Context): (() -> Unit)? {
    val intent = context.packageManager.getLaunchIntentForPackage(DISKS_PACKAGE) ?: return null
    return { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** Shared axis: the new screen slides in from the side the step is going to, the old one leaves the other way. */
private fun screenTransition(isReduced: Boolean): AnimatedContentTransitionScope<Screen>.() -> ContentTransform = {
    val direction = (SCREEN_ORDER.getValue(targetState) - SCREEN_ORDER.getValue(initialState)).coerceIn(-1, 1).takeIf { it != 0 } ?: 1
    val enter = fadeIn(tween(SCREEN_MS, delayMillis = 60, easing = EMPHASIZED)) +
        slideInHorizontally(tween(SCREEN_MS, easing = EMPHASIZED)) { direction * it / SLIDE_DIVISOR }
    val exit = fadeOut(tween(SCREEN_MS / 2, easing = EMPHASIZED)) +
        slideOutHorizontally(tween(SCREEN_MS, easing = EMPHASIZED)) { -direction * it / SLIDE_DIVISOR }
    val transitions = mapOf(
        true to (EnterTransition.None togetherWith ExitTransition.None),
        false to (enter togetherWith exit),
    )
    transitions.getValue(isReduced)
}

/** A screen moves a twelfth of its width: enough to say where it goes, little enough to stay calm. */
private const val SLIDE_DIVISOR = 12

@Composable
fun InstallerApp(viewModel: InstallerViewModel, isLive: Boolean, onReboot: () -> Unit, onClose: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resolver = context.applicationContext.contentResolver
    // Regional preferences add "-u-" extensions ("es-MX-u-fw-sun-ms-metric-mu-celsius"); the boot screen
    // only reads the language, and pc-installd refuses long tags.
    val locale = LocalConfiguration.current.locales[0].stripExtensions().toLanguageTag()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.readPackage(openerOf(resolver, it)) }
    }
    val keyPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.setDeveloperKey(openerOf(resolver, it)) }
    }
    val actions = Actions(
        close = onClose,
        openDisks = openDisksOf(context),
        askFormatDisk = viewModel::askFormatDisk,
        cancelFormatDisk = viewModel::cancelFormatDisk,
        confirmFormatDisk = viewModel::confirmFormatDisk,
        askCreateEsp = viewModel::askCreateEsp,
        cancelCreateEsp = viewModel::cancelCreateEsp,
        confirmCreateEsp = viewModel::confirmCreateEsp,
        askUseSpace = viewModel::askUseSpace,
        cancelUseSpace = viewModel::cancelUseSpace,
        confirmUseSpace = viewModel::confirmUseSpace,
        setKeepSettings = viewModel::setKeepSettings,
        chooseGoogleApps = viewModel::chooseGoogleApps,
        installWithoutGoogleApps = viewModel::installWithoutGoogleApps,
        closeGoogleAppsDialog = viewModel::closeGoogleAppsDialog,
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
        askDeveloperOn = viewModel::askDeveloperOn,
        askDeveloperOff = viewModel::askDeveloperOff,
        closeDeveloperDialog = viewModel::closeDeveloperDialog,
        pickDeveloperKey = {
            viewModel.closeDeveloperDialog()
            keyPicker.launch(PACKAGE_TYPES)
        },
        turnOffDeveloperMode = viewModel::turnOffDeveloperMode,
        askRemoveAddon = viewModel::askRemoveAddon,
        cancelRemoveAddon = viewModel::cancelRemoveAddon,
        removeAddon = viewModel::removeAddon,
        checkForUpdates = viewModel::checkForUpdates,
        download = viewModel::download,
        cancelDownload = viewModel::cancelDownload,
        openBootMenu = viewModel::openBootMenu,
        chooseBootDefault = viewModel::chooseBootDefault,
        restartTo = { viewModel.restartTo(it, onReboot) },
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
    val isReduced = rememberReducedMotion()
    BackHandler(enabled = state.screen in BACKABLE) { viewModel.back() }
    CompositionLocalProvider(LocalReducedMotion provides isReduced) {
        InstallerShell(step = stepOf(state, isLive)) {
            AnimatedContent(
                targetState = state.screen,
                transitionSpec = screenTransition(isReduced),
                label = "screen",
            ) { screen ->
                ScreenContent(screen, state, busy, isLive, actions)
            }
        }
    }
}
