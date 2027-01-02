package org.lineageos.pcinstaller.core

import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FirmwareRefreshTest {
    private val signature = "jcat bytes".toByteArray()

    private fun hex(algorithm: String, data: ByteArray) =
        MessageDigest.getInstance(algorithm).digest(data).joinToString("") { "%02x".format(it) }

    @Test
    fun signatureFwupdAlreadyHasIsCurrent() {
        assertTrue(FirmwareRefresh.isCurrent(signature, hex("SHA-256", signature)))
    }

    @Test
    fun checksumKindFollowsItsLengthLikeFwupd() {
        assertTrue(FirmwareRefresh.isCurrent(signature, hex("SHA-1", signature)))
        assertTrue(FirmwareRefresh.isCurrent(signature, hex("SHA-512", signature).uppercase()))
    }

    @Test
    fun newSignatureOrNoneYetIsNotCurrent() {
        assertFalse(FirmwareRefresh.isCurrent(signature, hex("SHA-256", "older".toByteArray())))
        assertFalse(FirmwareRefresh.isCurrent(signature, null))
        assertFalse(FirmwareRefresh.isCurrent(signature, ""))
    }

    @Test
    fun metadataNotNewerIsCurrentAnyOtherRefusalIsRejected() {
        assertEquals(FirmwareCheck.CURRENT, FirmwareRefresh.checkOf(FirmwareRefresh.NOTHING_TO_DO))
        assertEquals(FirmwareCheck.REJECTED, FirmwareRefresh.checkOf(7))
        assertEquals(FirmwareCheck.REJECTED, FirmwareRefresh.checkOf(0))
    }

    @Test
    fun onlyDownloadFailuresBlameTheInternet() {
        assertNull(FirmwareRefresh.messageOf(FirmwareCheck.UPDATED))
        assertNull(FirmwareRefresh.messageOf(FirmwareCheck.CURRENT))
        assertEquals(FirmwareMessage.CHECK_FAILED, FirmwareRefresh.messageOf(FirmwareCheck.DOWNLOAD_FAILED))
        assertEquals(FirmwareMessage.CHECK_REJECTED, FirmwareRefresh.messageOf(FirmwareCheck.REJECTED))
    }
}
