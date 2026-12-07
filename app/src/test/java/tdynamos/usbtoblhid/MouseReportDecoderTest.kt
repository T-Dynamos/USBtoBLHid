package tdynamos.usbtoblhid

import org.junit.Assert.*
import org.junit.Test

class MouseReportDecoderTest {
    private fun bytes(hex: String) = hex.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()
    private val begin = "05 01 09 02 a1 01 09 01 a1 00"
    private val buttons = "05 09 19 01 29 03 15 00 25 01 75 01 95 03 81 02 75 05 95 01 81 03"
    private val xy = "05 01 09 30 09 31 15 81 25 7f 75 08 95 02 81 06"
    private val wheel = "05 01 09 38 15 81 25 7f 75 08 95 01 81 06"
    private val end = "c0 c0"
    private fun decoder(hex: String = "$begin $buttons $xy $wheel $end") =
        MouseReportDecoder.parse(bytes(hex))!!

    @Test fun scrollUpAndDownAndButtonRelease() {
        val d = decoder()
        assertTrue(d.hasWheel)
        assertEquals(MouseReportDecoder.Motion(1, 4, -3, 1), d.decode(byteArrayOf(1, 4, -3, 1), 4))
        assertEquals(MouseReportDecoder.Motion(0, 0, 0, -1), d.decode(byteArrayOf(0, 0, 0, -1), 4))
    }

    @Test fun reportIdsAndVendorPaddingDoNotShiftWheel() {
        val d = decoder("$begin 85 05 $buttons $xy 06 00 ff 09 01 75 08 95 02 81 02 $wheel $end")
        assertEquals(MouseReportDecoder.Motion(3, -1, 2, -2),
            d.decode(byteArrayOf(5, 3, -1, 2, 99, 100, -2), 7))
        assertNull(d.decode(byteArrayOf(4, 3, -1, 2, 99, 100, -2), 7))
        assertNull(d.decode(byteArrayOf(5, 3, -1, 2, 99, 100, -2), 6))
    }

    @Test fun signedTwelveBitAxesAndUnalignedFields() {
        val d = decoder("$begin 05 01 09 30 09 31 16 00 f8 26 ff 07 75 0c 95 02 81 06 $wheel $end")
        assertEquals(MouseReportDecoder.Motion(0, -5, 0x123, -1),
            d.decode(bytes("fb 3f 12 ff"), 4))
    }

    @Test fun widerMotionIsSplitWithoutLosingDistanceOrButtons() {
        val d = decoder("$begin $buttons 05 01 09 30 09 31 16 00 80 26 ff 7f 75 10 95 02 81 06 $wheel $end")
        val motion = d.decode(bytes("05 2c 01 38 ff 80"), 6)!!
        assertEquals(MouseReportDecoder.Motion(5, 300, -200, -128), motion)
        val reports = motion.reports()
        assertEquals(300, reports.sumOf { it[1].toInt() })
        assertEquals(-200, reports.sumOf { it[2].toInt() })
        assertEquals(-128, reports.sumOf { it[3].toInt() })
        assertTrue(reports.all { it[0] == 5.toByte() && it.drop(1).all { axis -> axis.toInt() in -127..127 } })
    }

    @Test fun separateWheelReportsPreserveHeldButtons() {
        val d = decoder("$begin 85 01 $buttons $xy 85 02 $wheel $end")
        assertEquals(1, d.decode(bytes("01 01 02 03"), 4)!!.buttons)
        assertEquals(MouseReportDecoder.Motion(1, 0, 0, -1), d.decode(bytes("02 ff"), 2))
        assertEquals(MouseReportDecoder.Motion(0, 0, 0, 0), d.decode(bytes("01 00 00 00"), 4))
    }

    @Test fun threeByteMouseStillWorksWithoutWheel() {
        val d = decoder("$begin $buttons $xy $end")
        assertFalse(d.hasWheel)
        assertEquals(MouseReportDecoder.Motion(2, 1, -2, 0), d.decode(bytes("02 01 fe"), 3)?.let {
            MouseReportDecoder.Motion(it.buttons, it.x, it.y, it.wheel)
        })
    }

    @Test fun shortTransfersNeverReadStaleBytesOrChangeButtonState() {
        val d = decoder()
        val data = bytes("01 02 03 04")
        for (length in -1..3) assertNull(d.decode(data, length))
        assertNull(d.decode(data, 5))
        assertNull(d.decode(byteArrayOf(), 0))
    }

    @Test fun malformedAbsoluteAndNonMouseDescriptorsFallBackSafely() {
        val standard = bytes("$begin $buttons $xy $wheel $end")
        assertNull(MouseReportDecoder.parse(standard.copyOf(standard.size - 1)))
        assertNull(MouseReportDecoder.parse(bytes("05")))
        assertNull(MouseReportDecoder.parse(bytes("$begin $buttons ${xy.replace("81 06", "81 02")} $wheel $end")))
        assertNull(MouseReportDecoder.parse(bytes("${begin.replace("09 02", "09 04")} $buttons $xy $wheel $end")))
        assertNull(MouseReportDecoder.parse(bytes("$begin 75 20 96 ff ff 81 06 $end")))
    }
}
