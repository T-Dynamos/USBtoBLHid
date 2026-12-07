package tdynamos.usbtoblhid

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.hardware.input.InputManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import tdynamos.usbtoblhid.databinding.ActivityMainBinding

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent

import android.util.Log;



class MainActivity : AppCompatActivity(), HidUtils.ConnectionStateChangeListener {
    private lateinit var binding: ActivityMainBinding
    private lateinit var inputManager: InputManager
    private var fallbackInputUsed = false
    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = renderStatus()
    }
    private val bluetoothPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (isEnableBluetooth()) start() else showToast(R.string.toast_bluetooth_off)
    }
    private val discoverPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { }
    private val connectPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) ensureBluetooth() else showToast(R.string.toast_permission)
    }
    private val advertisePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) discover() else showToast(R.string.toast_permission)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        inputManager = getSystemService(InputManager::class.java)

        binding.root.isFocusableInTouchMode = true
        binding.root.requestFocus()
        

        binding.btnStart.setOnClickListener { ensureBluetooth() }
        binding.btnStop.setOnClickListener {
            stopService(Intent(this, HidBridgeService::class.java))
        }
        binding.btnPair.setOnClickListener {
            if (Build.VERSION.SDK_INT >= 31 && !hasPermission(Manifest.permission.BLUETOOTH_ADVERTISE)) {
                advertisePermission.launch(Manifest.permission.BLUETOOTH_ADVERTISE)
            } else discover()
        }
        if (!HidBridgeService.running) ensureBluetooth()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            binding.root.setOnCapturedPointerListener { _, event ->
                handleCapturedPointer(event)
                true
            }
        }
    }

    override fun onResume() {
        super.onResume()
        inputManager.registerInputDeviceListener(inputDeviceListener, null)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && hasMouseDevice()) {
            binding.root.post { binding.root.requestPointerCapture() }
        }
    }

    override fun onPause() {
        super.onPause()
        inputManager.unregisterInputDeviceListener(inputDeviceListener)
        binding.root.releasePointerCapture()
        if (fallbackInputUsed) {
            HidConsts.releaseAll()
            fallbackInputUsed = false
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && hasFocus && hasMouseDevice()) {
            binding.root.requestPointerCapture()
        }
    }

    override fun onStart() {
        super.onStart()
        HidUtils.connectionStateChangeListener = this
        registerReceiver(statusReceiver, IntentFilter(HidBridgeService.ACTION_STATUS))
        renderStatus()
    }

    override fun onStop() {
        unregisterReceiver(statusReceiver)
        if (HidUtils.connectionStateChangeListener === this) HidUtils.connectionStateChangeListener = null
        super.onStop()
    }

    private fun ensureBluetooth() {
        if (Build.VERSION.SDK_INT >= 31 && !hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) {
            connectPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
        } else if (!isEnableBluetooth()) {
            bluetoothPermission.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        } else start()
    }

    private fun discover() {
        if (!hasBluetoothPermission() || !isEnableBluetooth()) {
            showToast(R.string.toast_bluetooth_off)
            return
        }
        start()
        discoverPermission.launch(Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE))
    }

    private fun hasBluetoothPermission() = Build.VERSION.SDK_INT < 31 ||
        hasPermission(Manifest.permission.BLUETOOTH_CONNECT)

    private fun start() {
        startForegroundService(Intent(this, HidBridgeService::class.java))
    }

    private fun renderStatus() {
        binding.tvConnectStatus.text = when {
            !HidBridgeService.running -> getString(R.string.bridge_stopped)
            HidUtils.isConnected() && hasBluetoothPermission() -> {
                val name = try {
                    HidUtils.mDevice?.name ?: getString(R.string.bluetooth_host)
                } catch (_: SecurityException) {
                    getString(R.string.bluetooth_host)
                }
                "${getString(R.string.connected)} : $name"
            }
            else -> getString(R.string.ununited)
        }
        binding.tvInputStatus.text = HidBridgeService.inputStatus
    }

    override fun onConnecting() { runOnUiThread { renderStatus() } }
    override fun onConnected() { runOnUiThread { renderStatus() } }
    override fun onDisConnected() { runOnUiThread { renderStatus() } }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!HidUtils.isConnected()) {
            return super.dispatchKeyEvent(event)
        }

        // Send to HID keyboard handler
        if (handleKeyboardEvent(event)) {
            return true
        }

        return super.dispatchKeyEvent(event)
    }

    private fun handleKeyboardEvent(event: KeyEvent): Boolean {
        val device = event.device ?: return false
        if (device.isVirtual) return false

        // Ignore repeats; multi-key presses will be tracked in the buffer
        if (event.repeatCount > 0) return true

        fallbackInputUsed = true

        // Handle modifier keys first
        val modifierMask = InputHidMapper.keyCodeToModifierMask(event.keyCode)
        if (modifierMask != null) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                HidConsts.kbdKeyDown("M$modifierMask")
            } else if (event.action == KeyEvent.ACTION_UP) {
                HidConsts.kbdKeyUp("M$modifierMask")
            }
            return true
        }

        // Handle regular keys
        val usage = InputHidMapper.keyCodeToHidUsage(event.keyCode) ?: return false
        if (event.action == KeyEvent.ACTION_DOWN) {
            HidConsts.kbdKeyDown(usage.toString())  // Adds key to KeyBuffer
        } else if (event.action == KeyEvent.ACTION_UP) {
            HidConsts.kbdKeyUp(usage.toString())    // Removes key from KeyBuffer
        }

        return true
    }

    private fun handleCapturedPointer(event: MotionEvent): Boolean {
        fallbackInputUsed = true

        // Current button states
        val bs = event.buttonState
        val left   = bs and MotionEvent.BUTTON_PRIMARY   != 0
        val right  = bs and MotionEvent.BUTTON_SECONDARY != 0
        val middle = bs and MotionEvent.BUTTON_TERTIARY  != 0
        
        when (event.actionMasked) {

            MotionEvent.ACTION_MOVE,
            MotionEvent.ACTION_HOVER_MOVE -> {
                // Use relative motion for smooth fractional accumulation
                val dx = event.getAxisValue(MotionEvent.AXIS_RELATIVE_X)
                val dy = event.getAxisValue(MotionEvent.AXIS_RELATIVE_Y)
                // Send via optimized mouseMove function
                if (!HidUtils.isConnected()) return true
                HidConsts.mouseMove(dx, dy, 0f, left, right, middle)
            }

            MotionEvent.ACTION_SCROLL -> {
                // Vertical and horizontal scroll (round to int)
                val vScroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                val hScroll = event.getAxisValue(MotionEvent.AXIS_HSCROLL)
                val wheel = if (vScroll != 0f) vScroll else hScroll

                if (wheel != 0f) {
                    if (!HidUtils.isConnected()) return true
                    HidConsts.mouseMove(0f, 0f, wheel, left, right, middle)
                }
            }

            MotionEvent.ACTION_BUTTON_PRESS,
            MotionEvent.ACTION_BUTTON_RELEASE,
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_UP -> {
                // Only button state changed
                if (!HidUtils.isConnected()) return true
                HidConsts.mouseMove(0f, 0f, 0f, left, right, middle)
            }
        }

        return true
    }
    
    // mouse requestPointerCapture
    private val inputDeviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) {
            Log.i("MDEBUG", "MOUSE_ID: " + deviceId.toString());
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (isMouseDevice(deviceId)) {
                    binding.root.post { binding.root.requestPointerCapture() }
                }
            }
        }
        override fun onInputDeviceRemoved(deviceId: Int) {
        }
        override fun onInputDeviceChanged(deviceId: Int) {
        }
    }

    private fun hasMouseDevice(): Boolean {
        return inputManager.inputDeviceIds.any { isMouseDevice(it) }
    }

    private fun isMouseDevice(deviceId: Int): Boolean {
        val device = inputManager.getInputDevice(deviceId) ?: return false
        val isMouse = device.sources and InputDevice.SOURCE_MOUSE == InputDevice.SOURCE_MOUSE
        return isMouse && !device.isVirtual
    }
}
