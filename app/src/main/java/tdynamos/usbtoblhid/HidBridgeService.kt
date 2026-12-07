package tdynamos.usbtoblhid

import android.Manifest
import android.app.*
import android.content.*
import android.os.*
import androidx.core.app.NotificationCompat

/** Owns the bridge independently of the activity, including screen-off USB reads. */
class HidBridgeService : Service() {
    private lateinit var usbInput: UsbHidInput
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.bridge_channel), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1,
            Intent(this, HidBridgeService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        startForeground(1, NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_bridge)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.bridge_notification))
            .setContentIntent(open).setOngoing(true)
            .addAction(0, getString(R.string.stop_bridge), stop).build())
        usbInput = UsbHidInput(this) { status ->
            inputStatus = status
            sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName))
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if ((Build.VERSION.SDK_INT >= 31 && !hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) ||
            !isEnableBluetooth()) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            // The display may sleep while the CPU continues serving USB interrupt endpoints.
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:bridge").apply { acquire() }
            HidConsts.reporters()
            usbInput.start()
        } else {
            usbInput.scan()
        }
        HidUtils.registerApp(applicationContext)
        return START_STICKY
    }

    override fun onDestroy() {
        usbInput.close()
        HidConsts.stopReporters()
        HidUtils.unregisterApp()
        wakeLock?.let { if (it.isHeld) it.release() }
        running = false
        inputStatus = ""
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName))
        super.onDestroy()
    }

    override fun onBind(intent: Intent?) = null

    companion object {
        const val ACTION_STOP = "tdynamos.usbtoblhid.STOP"
        const val ACTION_STATUS = "tdynamos.usbtoblhid.STATUS"
        private const val CHANNEL = "hid_bridge"
        @Volatile var running = false
            private set
        @Volatile var inputStatus = ""
            private set
    }
}
