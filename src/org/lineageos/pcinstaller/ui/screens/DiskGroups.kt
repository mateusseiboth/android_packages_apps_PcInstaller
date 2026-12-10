package org.lineageos.pcinstaller.ui

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.SdCard
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import org.lineageos.pcinstaller.R
import org.lineageos.pcinstaller.core.DiskInfo
import org.lineageos.pcinstaller.core.InstallRules
import org.lineageos.pcinstaller.core.Partition
import org.lineageos.pcinstaller.core.SourceInfo

/** A disk and the partitions of it the daemon listed. */
class DiskGroup(val disk: DiskInfo, val partitions: List<Partition>) {
    /** True when the person can choose at least one of the partitions. */
    fun hasChoice(source: SourceInfo): Boolean = partitions.any { InstallRules.blockReason(it, source) == null }
}

/**
 * The disks to show: every disk the daemon knows with its partitions. A partition whose disk is not in the list
 * (a daemon that does not list disks) still gets a card, with what the partitions say about it.
 */
fun groupDisks(disks: List<DiskInfo>, partitions: List<Partition>): List<DiskGroup> {
    val byDisk = partitions.groupBy { it.disk }
    val known = disks.map { DiskGroup(it, byDisk[it.name].orEmpty()) }
    val unknown = byDisk.filterKeys { name -> disks.none { it.name == name } }.map { (name, list) -> DiskGroup(guessDisk(name, list), list) }
    return known + unknown
}

private fun guessDisk(name: String, partitions: List<Partition>) = DiskInfo(
    name = name,
    model = "",
    size = partitions.sumOf { it.size },
    transport = "other",
    isRemovable = false,
    isSource = partitions.any { it.isSource },
    table = "gpt",
    partitionCount = partitions.size,
    hasEsp = partitions.any { it.isEsp },
    isEmpty = false,
)

private val TRANSPORT_ICONS = mapOf(
    "nvme" to Icons.Rounded.Memory,
    "sata" to Icons.Rounded.Storage,
    "usb" to Icons.Rounded.Usb,
    "mmc" to Icons.Rounded.SdCard,
    "virtio" to Icons.Rounded.Cloud,
)

fun transportIcon(transport: String) = TRANSPORT_ICONS[transport] ?: Icons.Rounded.Storage

/** The model, or "Disk sda" for a disk that does not say one. */
@Composable
fun diskName(disk: DiskInfo): String = disk.model.ifBlank { stringResource(R.string.disk_unnamed, disk.name) }

/** "512 GB · NVMe · nvme0n1". */
fun diskSummary(context: Context, disk: DiskInfo): String =
    listOf(Texts.bytes(context, disk.size), context.getString(Texts.transport(disk.transport)), disk.name).joinToString(" · ")
