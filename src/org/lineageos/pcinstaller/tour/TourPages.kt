package org.lineageos.pcinstaller.tour

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Monitor
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.ToggleOn
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.VerticalSplit
import androidx.compose.material.icons.rounded.WebAsset
import androidx.compose.ui.graphics.vector.ImageVector
import org.lineageos.pcinstaller.R

/** Where the help page sends a report. */
const val ISSUES_URL = "https://github.com/mateusseiboth/android_device_pc_x86_64/issues"

/** A line of a page: its icon and its text, which may name a screen in <b> and a shortcut in <tt>. */
class TourPoint(val icon: ImageVector, val text: Int, val link: String? = null)

/** One of the two places to install. */
class TourCard(val icon: ImageVector, val title: Int, val body: Int)

/** A page of the tour: its illustration, a small heading, the title, a lead and what comes under it. */
class TourPage(val art: Art, val eyebrow: Int, val title: Int, val lead: Int, val body: TourBody)

val TOUR_PAGES = listOf(
    TourPage(
        Art.WELCOME, R.string.tour_welcome_eyebrow, R.string.tour_welcome_title, R.string.tour_welcome_lead,
        Points(TourPoint(Icons.Rounded.Keyboard, R.string.tour_welcome_keys)),
    ),
    TourPage(
        Art.LIVE, R.string.tour_live_eyebrow, R.string.tour_live_title, R.string.tour_live_lead,
        Points(
            TourPoint(Icons.Rounded.Shield, R.string.tour_live_try),
            TourPoint(Icons.Rounded.Usb, R.string.tour_live_persistent),
            TourPoint(Icons.Rounded.Download, R.string.tour_live_install),
        ),
    ),
    TourPage(
        Art.GOOGLE, R.string.tour_google_eyebrow, R.string.tour_google_title, R.string.tour_google_lead,
        Points(
            TourPoint(Icons.Rounded.Download, R.string.tour_google_installer),
            TourPoint(Icons.Rounded.Checklist, R.string.tour_google_setup),
            TourPoint(Icons.Rounded.Extension, R.string.tour_google_later),
            TourPoint(Icons.Rounded.Public, R.string.tour_google_chrome),
        ),
    ),
    TourPage(
        Art.CERT, R.string.tour_cert_eyebrow, R.string.tour_cert_title, R.string.tour_cert_lead,
        Points(
            TourPoint(Icons.Rounded.Badge, R.string.tour_cert_copy),
            TourPoint(Icons.Rounded.Public, R.string.tour_cert_register),
            TourPoint(Icons.Rounded.Schedule, R.string.tour_cert_wait),
            TourPoint(Icons.Rounded.Sync, R.string.tour_cert_no_id),
            TourPoint(Icons.Rounded.Info, R.string.tour_cert_after_install),
        ),
    ),
    TourPage(
        Art.LINUX, R.string.tour_linux_eyebrow, R.string.tour_linux_title, R.string.tour_linux_lead,
        Points(
            TourPoint(Icons.Rounded.Terminal, R.string.tour_linux_pick),
            TourPoint(Icons.Rounded.WebAsset, R.string.tour_linux_windows),
            TourPoint(Icons.Rounded.Folder, R.string.tour_linux_files),
            TourPoint(Icons.Rounded.ToggleOn, R.string.tour_linux_nothing),
        ),
    ),
    TourPage(
        Art.INSTALL, R.string.tour_where_eyebrow, R.string.tour_where_title, R.string.tour_where_lead,
        Places(
            cards = listOf(
                TourCard(Icons.Rounded.VerticalSplit, R.string.tour_where_folder_title, R.string.tour_where_folder_body),
                TourCard(Icons.Rounded.Storage, R.string.tour_where_partition_title, R.string.tour_where_partition_body),
            ),
            tips = listOf(
                TourPoint(Icons.Rounded.Shield, R.string.tour_where_bitlocker),
                TourPoint(Icons.Rounded.Schedule, R.string.tour_where_clock),
            ),
        ),
    ),
    TourPage(
        Art.UPDATES, R.string.tour_updates_eyebrow, R.string.tour_updates_title, R.string.tour_updates_lead,
        Points(
            TourPoint(Icons.Rounded.Sync, R.string.tour_updates_stay),
            TourPoint(Icons.Rounded.History, R.string.tour_updates_previous),
            TourPoint(Icons.Rounded.Info, R.string.tour_updates_installed),
        ),
    ),
    TourPage(
        Art.PC, R.string.tour_pc_eyebrow, R.string.tour_pc_title, R.string.tour_pc_lead,
        Points(
            TourPoint(Icons.Rounded.Keyboard, R.string.tour_pc_keymapper),
            TourPoint(Icons.Rounded.SportsEsports, R.string.tour_pc_games),
            // Official builds always carry the ARM translation (buildkit preflight fails without vendor/pc-ndk-local).
            TourPoint(Icons.Rounded.PhoneAndroid, R.string.tour_pc_arm),
        ),
    ),
    TourPage(
        Art.HELP, R.string.tour_help_eyebrow, R.string.tour_help_title, R.string.tour_help_lead,
        Points(
            TourPoint(Icons.Rounded.FolderZip, R.string.tour_help_logs),
            TourPoint(Icons.Rounded.BugReport, R.string.tour_help_issue, link = ISSUES_URL),
            TourPoint(Icons.Rounded.Monitor, R.string.tour_help_graphics),
        ),
    ),
    TourPage(Art.READY, R.string.tour_ready_eyebrow, R.string.tour_ready_title, R.string.tour_ready_lead, Ready),
)
