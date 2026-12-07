package tdynamos.usbtoblhid

import org.junit.Assert.*
import org.junit.Test

class BootHidReportsTest {
    @Test fun keyboardPreservesModifiersAndSimultaneousKeys() {
        val packet = byteArrayOf(0x22, 99, 4, 5, 6, 7, 8, 9)
        assertArrayEquals(byteArrayOf(0x22, 0, 4, 5, 6, 7, 8, 9), BootHidReports.keyboard(packet, 8))
        // A USB read buffer may be reused immediately after enqueueing a report.
        val report = BootHidReports.keyboard(packet, 8)!!
        packet.fill(0)
        assertEquals(4.toByte(), report[2])
    }

    @Test fun windowsTabAndWindowsCAreForwardedWithGuiModifiersAndReleases() {
        // USB boot modifier bit 3 is Left GUI (Windows); bit 7 is Right GUI.
        for (modifier in listOf(0x08, 0x80)) {
            for (usage in listOf(0x2b, 0x06)) { // Tab, C
                val press = byteArrayOf(modifier.toByte(), 0, usage.toByte(), 0, 0, 0, 0, 0)
                assertArrayEquals(press, BootHidReports.keyboard(press, press.size))
                val releaseKey = byteArrayOf(modifier.toByte(), 0, 0, 0, 0, 0, 0, 0)
                assertArrayEquals(releaseKey, BootHidReports.keyboard(releaseKey, releaseKey.size))
                assertArrayEquals(ByteArray(8), BootHidReports.keyboard(ByteArray(8), 8))
            }
        }
    }

    @Test fun keyboardReleaseAndRolloverAreForwarded() {
        assertArrayEquals(ByteArray(8), BootHidReports.keyboard(ByteArray(8), 8))
        val rollover = byteArrayOf(1, 0, 1, 1, 1, 1, 1, 1)
        assertArrayEquals(rollover, BootHidReports.keyboard(rollover, 8))
    }

    @Test fun shortOrInvalidTransfersCannotBecomeKeyOrMouseEvents() {
        for (length in -1..7) assertNull(BootHidReports.keyboard(ByteArray(8), length))
        for (length in -1..2) assertNull(BootHidReports.mouse(ByteArray(8), length))
        assertNull(BootHidReports.keyboard(ByteArray(7), 8))
        assertNull(BootHidReports.mouse(ByteArray(2), 3))
    }

    @Test fun mousePreservesSignedMotionAndMasksReservedButtons() {
        assertArrayEquals(byteArrayOf(5, -127, 127, 0),
            BootHidReports.mouse(byteArrayOf(0xfd.toByte(), -128, 127), 3))
        assertArrayEquals(byteArrayOf(0, -3, 4, 0),
            BootHidReports.mouse(byteArrayOf(0, -3, 4), 3))
    }

    @Test fun vendorExtensionsAreNotMisinterpretedAsWheelOrKeys() {
        assertArrayEquals(byteArrayOf(1, 2, 3, 0),
            BootHidReports.mouse(byteArrayOf(1, 2, 3, 99, 100), 5))
        assertArrayEquals(byteArrayOf(2, 0, 4, 0, 0, 0, 0, 0),
            BootHidReports.keyboard(byteArrayOf(2, 0, 4, 0, 0, 0, 0, 0, 99), 9))
    }
}
