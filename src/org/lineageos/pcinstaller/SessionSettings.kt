package org.lineageos.pcinstaller

import android.app.UiModeManager
import android.content.Context
import android.hardware.input.InputManager
import android.hardware.input.KeyboardLayoutSelectionResult
import android.os.LocaleList
import android.os.UserHandle
import android.provider.Settings
import android.view.InputDevice
import android.view.inputmethod.InputMethodManager
import java.util.TimeZone

/**
 * What the live session was set to, as the key=value lines the first start of the installed system reads from
 * misc/pc-setup/carry.conf (README, "Keep the settings"). A setting that cannot be read is left out.
 */
object SessionSettings {
    private const val SOURCE = "live"
    private val NIGHT_MODES = setOf(UiModeManager.MODE_NIGHT_AUTO, UiModeManager.MODE_NIGHT_NO, UiModeManager.MODE_NIGHT_YES)
    private val HOURS = mapOf("12" to "0", "24" to "1")

    private val READERS: List<Pair<String, (Context) -> String?>> = listOf(
        "time_zone" to { _ -> TimeZone.getDefault().id },
        "locales" to { _ -> LocaleList.getDefault().toLanguageTags() },
        "keyboard_layouts" to ::readKeyboardLayouts,
        "night_mode" to ::readNightMode,
        "time_24h" to ::readTime24h,
        "source" to { _ -> SOURCE },
    )

    /** The settings that could be read; the caller turns them into the blob (core's Carry). */
    fun read(context: Context): Map<String, String> =
        READERS.mapNotNull { (key, reader) -> runCatching { reader(context) }.getOrNull()?.let { key to it } }.toMap()

    private fun readNightMode(context: Context): String? =
        context.getSystemService(UiModeManager::class.java)?.nightMode?.takeIf { it in NIGHT_MODES }?.toString()

    /** Empty when the clock follows the language (the setting was never chosen). */
    private fun readTime24h(context: Context): String =
        HOURS[Settings.System.getString(context.contentResolver, Settings.System.TIME_12_24)].orEmpty()

    /** The layouts the person picked for the physical keyboards; a keyboard on automatic is not carried. */
    private fun readKeyboardLayouts(context: Context): String {
        val input = context.getSystemService(InputManager::class.java) ?: return ""
        val ime = context.getSystemService(InputMethodManager::class.java) ?: return ""
        val userId = UserHandle.myUserId()
        val info = ime.getCurrentInputMethodInfoAsUser(UserHandle.of(userId)) ?: return ""
        val subtype = ime.currentInputMethodSubtype
        return InputDevice.getDeviceIds().toList().mapNotNull { input.getInputDevice(it) }
            .filter { it.isFullKeyboard && !it.isVirtual }
            .mapNotNull { input.getKeyboardLayoutForInputDevice(it.identifier, userId, info, subtype) }
            .filter { it.selectionCriteria == KeyboardLayoutSelectionResult.LAYOUT_SELECTION_CRITERIA_USER }
            .mapNotNull { it.layoutDescriptor }.distinct().joinToString(",")
    }
}
