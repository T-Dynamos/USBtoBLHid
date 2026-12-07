package tdynamos.usbtoblhid

/** Decodes relative mouse fields from the device's HID report descriptor, including Wheel. */
class MouseReportDecoder private constructor(
    private val layouts: Map<Int, Layout>, private val numbered: Boolean
) {
    private data class Field(val offset: Int, val size: Int, val signed: Boolean, val usage: Int)
    private data class Layout(var bits: Int = 0, val fields: MutableList<Field> = mutableListOf())
    private data class Globals(var page: Int = 0, var minimum: Int = 0,
                               var size: Int = 0, var count: Int = 0, var id: Int = 0)
    private var buttons = 0
    val hasWheel: Boolean get() = layouts.values.any { layout -> layout.fields.any { it.usage == WHEEL } }

    data class Motion(val buttons: Int, val x: Int, val y: Int, val wheel: Int) {
        /** Bluetooth advertises signed 8-bit axes. Split wider USB values without losing distance. */
        fun reports(): List<ByteArray> {
            val reports = mutableListOf<ByteArray>()
            var dx = x
            var dy = y
            var scroll = wheel
            do {
                val sx = dx.coerceIn(-127, 127)
                val sy = dy.coerceIn(-127, 127)
                val sw = scroll.coerceIn(-127, 127)
                reports.add(byteArrayOf(buttons.toByte(), sx.toByte(), sy.toByte(), sw.toByte()))
                dx -= sx
                dy -= sy
                scroll -= sw
            } while (dx != 0 || dy != 0 || scroll != 0)
            return reports
        }
    }

    fun decode(data: ByteArray, length: Int): Motion? {
        if (length < 0 || length > data.size || (numbered && length == 0)) return null
        val id = if (numbered) data[0].toInt() and 255 else 0
        val layout = layouts[id] ?: return null
        val prefix = if (numbered) 8 else 0
        if (length * 8 < layout.bits + prefix) return null
        var x = 0
        var y = 0
        var wheel = 0
        for (field in layout.fields) {
            var value = 0
            for (bit in 0 until field.size) {
                val offset = prefix + field.offset + bit
                value = value or (((data[offset / 8].toInt() ushr (offset % 8)) and 1) shl bit)
            }
            if (field.signed && value and (1 shl (field.size - 1)) != 0) value -= 1 shl field.size
            when (field.usage) {
                X -> x = value
                Y -> y = value
                WHEEL -> wheel = value
                else -> {
                    val mask = 1 shl (field.usage - BUTTON_ONE)
                    buttons = if (value != 0) buttons or mask else buttons and mask.inv()
                }
            }
        }
        return Motion(buttons, x, y, wheel)
    }

    companion object {
        private const val X = 0x10030
        private const val Y = 0x10031
        private const val WHEEL = 0x10038
        private const val BUTTON_ONE = 0x90001

        /** Unsupported/malformed layouts return null so callers can retain boot-mode input. */
        fun parse(descriptor: ByteArray): MouseReportDecoder? {
            val layouts = mutableMapOf<Int, Layout>()
            var globals = Globals()
            val saved = mutableListOf<Globals>()
            val collections = mutableListOf<Boolean>()
            val usages = mutableListOf<Int>()
            var usageMin: Int? = null
            var usageMax: Int? = null
            var numbered = false
            var pos = 0
            while (pos < descriptor.size) {
                val header = descriptor[pos++].toInt() and 255
                // Long/reserved items and alternative usage sets are outside this decoder's scope.
                if (header == 0xfe) return null
                val size = when (header and 3) { 3 -> 4; else -> header and 3 }
                if (pos + size > descriptor.size) return null
                var value = 0
                repeat(size) { value = value or ((descriptor[pos++].toInt() and 255) shl (it * 8)) }
                val type = (header ushr 2) and 3
                val tag = header ushr 4
                when (type) {
                    1 -> when (tag) {
                        0 -> globals.page = value
                        1 -> globals.minimum = if (size in 1..3 && value and (1 shl (size * 8 - 1)) != 0)
                            value - (1 shl (size * 8)) else value
                        7 -> { if (value !in 0..32) return null; globals.size = value }
                        8 -> { if (value !in 1..255) return null; globals.id = value; numbered = true }
                        9 -> { if (value !in 0..4096) return null; globals.count = value }
                        10 -> { if (saved.size >= 32) return null; saved.add(globals.copy()) }
                        11 -> { if (saved.isEmpty()) return null; globals = saved.removeAt(saved.lastIndex) }
                    }
                    2 -> {
                        val usage = if (size == 4) value else (globals.page shl 16) or value
                        when (tag) {
                            0 -> { if (usages.size >= 4096) return null; usages.add(usage) }
                            1 -> usageMin = usage
                            2 -> usageMax = usage
                            10 -> return null // Delimiter/alternative usage sets.
                        }
                    }
                    0 -> {
                        when (tag) {
                            10 -> {
                                if (collections.size >= 32) return null
                                // Track mouse Application collections through nested Pointer collections.
                                collections.add(if (value == 1) usages.firstOrNull() == 0x10002
                                    else collections.lastOrNull() == true)
                            }
                            12 -> {
                                if (collections.isEmpty()) return null
                                collections.removeAt(collections.lastIndex)
                            }
                            8 -> {
                                val layout = layouts.getOrPut(globals.id) { Layout() }
                                val bits = globals.size * globals.count
                                if (layout.bits + bits > 32768) return null
                                if (collections.lastOrNull() == true && value and 3 == 2) {
                                    for (index in 0 until globals.count) {
                                        val usage = usages.getOrNull(index) ?: run {
                                            val min = usageMin
                                            val max = usageMax
                                            if (min != null && max != null && min <= max &&
                                                index.toLong() <= max.toLong() - min) min + index
                                            else usages.lastOrNull()
                                        } ?: continue
                                        val axis = usage == X || usage == Y || usage == WHEEL
                                        val button = usage in BUTTON_ONE..(BUTTON_ONE + 2)
                                        if (!axis && !button) continue
                                        // Absolute axes/touchpads must not be interpreted as relative motion.
                                        if (globals.size !in 1..16 || (axis && value and 4 == 0)) return null
                                        if (layout.fields.any { it.usage == usage }) return null
                                        layout.fields.add(Field(layout.bits + index * globals.size,
                                            globals.size, globals.minimum < 0, usage))
                                    }
                                }
                                // Every Input item contributes to offsets, including padding/vendor fields.
                                layout.bits += bits
                            }
                        }
                        usages.clear()
                        usageMin = null
                        usageMax = null
                    }
                    else -> return null
                }
            }
            if (collections.isNotEmpty() || saved.isNotEmpty()) return null
            if (numbered && layouts.containsKey(0)) return null
            val mouseLayouts = layouts.filterValues { it.fields.isNotEmpty() }
            val fields = mouseLayouts.values.flatMap { it.fields }
            if (fields.none { it.usage == X } || fields.none { it.usage == Y }) return null
            return MouseReportDecoder(mouseLayouts, numbered)
        }
    }
}
