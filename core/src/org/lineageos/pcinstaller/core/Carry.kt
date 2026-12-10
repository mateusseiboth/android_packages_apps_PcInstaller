package org.lineageos.pcinstaller.core

/**
 * The settings of a live session that go to the installed system (README, "Keep the settings"): key=value lines the
 * first start reads from misc/pc-setup/carry.conf. Keys are [a-z_]+, a value is one line without control characters.
 */
object Carry {
    /** What pc-installd accepts: bytes of the whole blob, and the pieces the INSTALL line carries it in. */
    const val MAX_BYTES = 1024
    private const val CHUNK_BYTES = 160
    private val KEY = Regex("[a-z_]+")

    /** The blob for [settings]; a pair with a bad key or an empty value is left out, and so is what does not fit. */
    fun build(settings: Map<String, String>): String {
        val lines = settings.mapNotNull { (key, value) -> toLine(key, value) }
        return lines.fold("") { blob, line -> (blob + line).takeIf(::isFitting) ?: blob }
    }

    /** The blob in pieces of at most [CHUNK_BYTES] bytes of UTF-8, which stay under the field size of the line. */
    fun split(blob: String): List<String> {
        val pieces = mutableListOf<String>()
        val current = StringBuilder()
        var bytes = 0
        for (c in blob) {
            val size = c.toString().toByteArray(Charsets.UTF_8).size
            if (bytes + size > CHUNK_BYTES) {
                pieces += current.toString()
                current.clear()
                bytes = 0
            }
            current.append(c)
            bytes += size
        }
        return (pieces + current.toString()).filter { it.isNotEmpty() }
    }

    private fun isFitting(text: String): Boolean = text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES

    private fun toLine(key: String, value: String): String? {
        val clean = value.filter { it >= ' ' && it != '\u007f' }.trim()
        return "$key=$clean\n".takeIf { KEY.matches(key) && clean.isNotEmpty() }
    }
}
