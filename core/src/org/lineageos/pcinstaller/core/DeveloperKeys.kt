package org.lineageos.pcinstaller.core

import java.util.Base64

/**
 * The public key file the person picks for developer mode, as pc-installd wants it (DER). `openssl rsa -pubout`
 * and `openssl x509` write PEM; a DER file passes as it is. pc-installd checks the key itself.
 */
object DeveloperKeys {
    private const val MAX_BYTES = 16 * 1024
    private val PEM = Regex("-----BEGIN (PUBLIC KEY|CERTIFICATE)-----([A-Za-z0-9+/=\\s]+)-----END \\1-----")

    /** The DER bytes, or null when the file is empty, too large, or PEM of another kind (a private key is refused). */
    fun toDer(file: ByteArray): ByteArray? {
        if (file.isEmpty() || file.size > MAX_BYTES) return null
        val text = file.toString(Charsets.US_ASCII)
        if (!text.contains("-----BEGIN")) return file
        val body = PEM.find(text)?.groupValues?.get(2) ?: return null
        return runCatching { Base64.getMimeDecoder().decode(body) }.getOrNull()
    }
}
