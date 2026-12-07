package tdynamos.usbtoblhid

/** Fixed USB HID boot layouts. Never guess a report-protocol layout or report ID. */
object BootHidReports {
    fun keyboard(data: ByteArray, length: Int): ByteArray? {
        if (length < 8 || length > data.size) return null
        return data.copyOf(8).also { it[1] = 0 }
    }

    fun mouse(data: ByteArray, length: Int): ByteArray? {
        if (length < 3 || length > data.size) return null
        // Boot mode only standardizes three buttons and X/Y, not a wheel byte.
        return byteArrayOf((data[0].toInt() and 7).toByte(),
            data[1].toInt().coerceAtLeast(-127).toByte(),
            data[2].toInt().coerceAtLeast(-127).toByte(), 0)
    }
}
