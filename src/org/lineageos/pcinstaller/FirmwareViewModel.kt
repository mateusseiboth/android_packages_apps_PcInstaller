package org.lineageos.pcinstaller

import android.app.Application
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.freedesktop.fwupd.IFwupd
import org.lineageos.pcinstaller.core.FirmwareAfter
import org.lineageos.pcinstaller.core.FirmwareCheck
import org.lineageos.pcinstaller.core.FirmwareDevice
import org.lineageos.pcinstaller.core.FirmwareMessage
import org.lineageos.pcinstaller.core.FirmwarePower
import org.lineageos.pcinstaller.core.FirmwareRefresh
import org.lineageos.pcinstaller.core.FirmwareState
import org.lineageos.pcinstaller.core.PowerState

/**
 * System updates > Firmware: the switch, the devices and their updates, one install at a time. Off by default; nothing
 * runs and nothing is downloaded until the person turns the switch on, and every update waits for their confirmation.
 */
class FirmwareViewModel(application: Application) : AndroidViewModel(application) {
    private val _state = MutableStateFlow(FirmwareState(isOn = FirmwareRepository.isOn()))
    val state: StateFlow<FirmwareState> = _state.asStateFlow()

    private val dir = File(application.cacheDir, "firmware")
    private var fwupd: IFwupd? = null
    private val listener = FirmwareListener(
        onProgress = { percent -> _state.update { it.copy(percent = percent.coerceIn(0, 100)) } },
        onRequest = { text -> _state.update { it.copy(request = text) } },
    )

    init {
        if (state.value.isOn) load(refresh = false)
    }

    fun setOn(on: Boolean) {
        if (state.value.isBusy) return
        FirmwareRepository.setOn(on)
        fwupd = null
        _state.value = FirmwareState(isOn = on)
        if (on) load(refresh = true)
    }

    /** "Check for updates": new LVFS metadata, then the devices again. */
    fun check() = load(refresh = true)

    /** An update starts with its confirmation, unless the battery says it cannot start now. */
    fun ask(device: FirmwareDevice) {
        val problem = FirmwarePower.findProblem(device, readPower())
        _state.update { it.copy(confirming = device.takeIf { problem == null }, powerProblem = problem, message = null) }
    }

    fun cancel() = _state.update { it.copy(confirming = null, powerProblem = null) }

    fun confirm() {
        if (state.value.isBusy) return
        val device = state.value.confirming ?: return
        val service = fwupd ?: return
        _state.update { it.copy(confirming = null, installing = device, percent = 0, request = null, message = null) }
        runTask {
            val step = FirmwareRepository.install(service, device, dir)
            val message = INSTALL_MESSAGES.getValue(step) ?: finishedMessage(device)
            reload(service).copy(installing = null, request = null, message = message)
        }
    }

    private fun load(refresh: Boolean) = runTask {
        val service = fwupd ?: FirmwareRepository.connect()?.also(::attach)
            ?: return@runTask state.value.copy(message = FirmwareMessage.UNAVAILABLE)
        val check = FirmwareCheck.CURRENT.takeUnless { refresh } ?: FirmwareRepository.refresh(service, dir)
        reload(service).copy(message = FirmwareRefresh.messageOf(check))
    }

    private fun attach(service: IFwupd) {
        fwupd = service
        FirmwareRepository.listen(service, listener)
    }

    private fun reload(service: IFwupd): FirmwareState = state.value.copy(
        isLoaded = true,
        devices = FirmwareRepository.findDevices(service),
        history = FirmwareRepository.findHistory(service),
    )

    /** The work runs on its own thread; the page shows the busy state until it ends. */
    private fun runTask(task: () -> FirmwareState) {
        if (state.value.isBusy) return
        _state.update { it.copy(isBusy = true, message = null) }
        viewModelScope.launch(Dispatchers.IO) {
            // A call that throws (the daemon restarted or stopped): the next one connects again.
            val next = runCatching { task() }.getOrElse {
                fwupd = null
                state.value.copy(installing = null, request = null, message = FirmwareMessage.UNAVAILABLE)
            }
            _state.value = next.copy(isBusy = false)
        }
    }

    /** The sticky battery broadcast: present, on the charger, and the charge in percent. */
    private fun readPower(): PowerState {
        val battery = getApplication<Application>().registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return PowerState(hasBattery = false, isPlugged = true, percent = 100)
        val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        return PowerState(
            hasBattery = battery.getBooleanExtra(BatteryManager.EXTRA_PRESENT, false),
            isPlugged = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0,
            percent = level * 100 / scale,
        )
    }

    private companion object {
        /** null: installed, and the device says what comes next (finishedMessage). */
        val INSTALL_MESSAGES = mapOf(
            FirmwareRepository.InstallStep.DONE to null,
            FirmwareRepository.InstallStep.DOWNLOAD_FAILED to FirmwareMessage.DOWNLOAD_FAILED,
            FirmwareRepository.InstallStep.INSTALL_FAILED to FirmwareMessage.INSTALL_FAILED,
        )
        val RESTART_AFTER = setOf(FirmwareAfter.RESTART, FirmwareAfter.SHUTDOWN)

        fun finishedMessage(device: FirmwareDevice): FirmwareMessage =
            FirmwareMessage.RESTART_TO_FINISH.takeIf { device.afterUpdate in RESTART_AFTER } ?: FirmwareMessage.INSTALLED
    }
}
