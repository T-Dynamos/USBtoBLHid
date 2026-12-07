package tdynamos.usbtoblhid

import android.app.PendingIntent
import android.content.*
import android.hardware.usb.*
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.nio.ByteBuffer
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/** Claims only boot HID interfaces; unsupported interfaces stay with Android. */
class UsbHidInput(private val context: Context, private val onStatus: (String) -> Unit) {
    private val manager = context.getSystemService(UsbManager::class.java)
    private val readers = mutableMapOf<String, Reader>()
    private val attempted = mutableSetOf<String>()
    private val errors = mutableSetOf<String>()
    private var requesting: String? = null
    private var started = false
    private val permissionAction = "${context.packageName}.USB_PERMISSION"
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
            when (intent.action) {
                permissionAction -> {
                    if (device?.deviceName != requesting) return
                    requesting = null
                    scanDevices()
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> scanDevices()
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    device ?: return
                    readers.filterValues { it.deviceName == device.deviceName }.keys.toList().forEach {
                        readers.remove(it)?.close()
                    }
                    attempted.remove(device.deviceName)
                    errors.removeAll { it.startsWith("${device.deviceName}:") }
                    HidConsts.releaseAll()
                    if (requesting == device.deviceName) requesting = null
                    scanDevices()
                }
            }
        }
    }

    fun start() {
        if (started) return
        started = true
        context.registerReceiver(receiver, IntentFilter(permissionAction).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        })
        scanDevices()
    }

    /** A user-initiated retry may ask again after a denied permission or failed claim. */
    fun scan() {
        attempted.clear()
        errors.clear()
        scanDevices()
    }

    private fun scanDevices() {
        if (!started) return
        val devices = manager.deviceList.values.toList()
        for (device in devices) {
            val interfaces = (0 until device.interfaceCount).map { device.getInterface(it) }
                .filter { it.interfaceClass == UsbConstants.USB_CLASS_HID &&
                    it.interfaceSubclass == 1 && it.interfaceProtocol in 1..2 }
            if (interfaces.isEmpty()) continue
            if (!manager.hasPermission(device)) {
                if (requesting == null && attempted.add(device.deviceName)) {
                    requesting = device.deviceName
                    val permission = PendingIntent.getBroadcast(context, 0,
                        Intent(permissionAction).setPackage(context.packageName),
                        PendingIntent.FLAG_UPDATE_CURRENT or
                            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
                    manager.requestPermission(device, permission)
                }
                continue
            }
            for (intf in interfaces) {
                val key = "${device.deviceName}:${intf.id}"
                if (readers.containsKey(key) || key in errors) continue
                val endpoint = (0 until intf.endpointCount).map { intf.getEndpoint(it) }
                    .firstOrNull { it.direction == UsbConstants.USB_DIR_IN &&
                        it.type == UsbConstants.USB_ENDPOINT_XFER_INT } ?: continue
                var connection: UsbDeviceConnection? = null
                var handedOff = false
                try {
                    connection = manager.openDevice(device)
                    if (connection == null) { errors.add(key); continue }
                    if (!connection.claimInterface(intf, true)) {
                        errors.add(key)
                        continue
                    }
                    // Wheel is not standardized in boot mode. Decode the declared report layout.
                    var mouseDecoder = if (intf.interfaceProtocol == 2) {
                        val descriptor = ByteArray(4096)
                        val length = connection.controlTransfer(0x81, 0x06, 0x2200,
                            intf.id, descriptor, descriptor.size, 1000)
                        if (length in 1 until descriptor.size)
                            MouseReportDecoder.parse(descriptor.copyOf(length)) else null
                    } else null
                    if (mouseDecoder != null &&
                        connection.controlTransfer(0x21, 0x0b, 1, intf.id, null, 0, 1000) < 0) {
                        mouseDecoder = null
                    }
                    // Keyboards and unsupported mouse descriptors retain the proven boot path.
                    if (mouseDecoder == null &&
                        connection.controlTransfer(0x21, 0x0b, 0, intf.id, null, 0, 1000) < 0) {
                        errors.add(key)
                        continue
                    }
                    val reader = Reader(device.deviceName, connection, intf, endpoint, mouseDecoder)
                    readers[key] = reader
                    handedOff = true
                    reader.start {
                        if (started && readers[key] === reader) {
                            readers.remove(key)
                            errors.add(key)
                            HidConsts.releaseAll()
                            updateStatus()
                        }
                    }
                } catch (e: RuntimeException) {
                    errors.add(key)
                } finally {
                    if (!handedOff) {
                        connection?.releaseInterface(intf)
                        connection?.close()
                    }
                }
            }
        }
        updateStatus()
    }

    private fun updateStatus() {
        val mice = readers.values.filter { it.intf.interfaceProtocol == 2 }
        val wheelStatus = when {
            mice.isEmpty() -> ""
            mice.any { it.mouseDecoder?.hasWheel != true } -> " " + context.getString(R.string.usb_mouse_basic)
            else -> " " + context.getString(R.string.usb_mouse_wheel)
        }
        onStatus(when {
            readers.isNotEmpty() -> context.getString(R.string.usb_reading, readers.size) + wheelStatus +
                (if (errors.isNotEmpty()) " " + context.getString(R.string.usb_partial) else "")
            requesting != null -> context.getString(R.string.usb_permission)
            else -> context.getString(R.string.usb_unavailable)
        })
    }

    fun close() {
        if (!started) return
        started = false
        context.unregisterReceiver(receiver)
        readers.values.forEach { it.close() }
        readers.clear()
    }

    private class Reader(val deviceName: String, val connection: UsbDeviceConnection,
                         val intf: UsbInterface, val endpoint: UsbEndpoint,
                         val mouseDecoder: MouseReportDecoder?) {
        private val active = AtomicBoolean(true)
        private val request = UsbRequest()

        fun start(onFailure: () -> Unit) {
            Thread({
                try {
                    check(request.initialize(connection, endpoint))
                    val buffer = ByteBuffer.allocateDirect(endpoint.maxPacketSize)
                    while (active.get()) {
                        buffer.clear()
                        check(request.queue(buffer))
                        var completed = false
                        while (active.get() && !completed) {
                            try {
                                check(connection.requestWait(1000) === request)
                                completed = true
                            } catch (_: TimeoutException) {
                                // A quiet keyboard can have a request pending indefinitely.
                            }
                        }
                        if (!active.get()) break
                        val length = buffer.position()
                        val bytes = ByteArray(length)
                        buffer.flip()
                        buffer.get(bytes)
                        if (mouseDecoder != null) {
                            mouseDecoder.decode(bytes, length)?.reports()?.forEach {
                                HidConsts.sendMouseReport(it)
                            }
                        } else {
                            val report = if (intf.interfaceProtocol == 1)
                                BootHidReports.keyboard(bytes, length) else BootHidReports.mouse(bytes, length)
                            if (report != null) HidConsts.sendBootReport(intf.interfaceProtocol, report)
                        }
                    }
                } catch (_: RuntimeException) {
                    // Removal, revoked USB access, or a failed endpoint; retry from the UI.
                } finally {
                    active.set(false)
                    request.close()
                    // Restore report protocol before returning the interface to Android.
                    connection.controlTransfer(0x21, 0x0b, 1, intf.id, null, 0, 500)
                    connection.releaseInterface(intf)
                    connection.close()
                    Handler(Looper.getMainLooper()).post(onFailure)
                }
            }, "usb-hid-${intf.id}").start()
        }

        fun close() {
            active.set(false)
            request.cancel()
        }
    }
}
