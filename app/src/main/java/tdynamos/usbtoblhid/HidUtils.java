package tdynamos.usbtoblhid;

import android.Manifest;
import android.bluetooth.*;
import android.content.pm.PackageManager;
import android.os.Build;
import android.content.Context;
import android.util.Log;

public class HidUtils {
    public static final String TAG = "Hid-Utils";
    public static volatile boolean _connected;
    public static volatile boolean isRegister;
    public static volatile ConnectionStateChangeListener connectionStateChangeListener;
    static volatile BluetoothDevice mDevice;
    static volatile BluetoothHidDevice mHidDevice;
    private static BluetoothAdapter adapter;
    private static boolean active;
    private static boolean registrationPending;
    private static int generation;

    public interface ConnectionStateChangeListener {
        void onConnecting();
        void onConnected();
        void onDisConnected();
    }

    // Called only from the service/main thread. Reopening an activity cannot register twice.
    public static void registerApp(Context context) {
        if (active) {
            if (!isRegister && !registrationPending && mHidDevice != null) registerHid(context, generation);
            return;
        }
        BluetoothManager manager = context.getSystemService(BluetoothManager.class);
        adapter = manager.getAdapter();
        if (adapter == null || !adapter.isEnabled()) return;
        active = true;
        final int session = ++generation;
        final BluetoothAdapter sessionAdapter = adapter;
        boolean requested = adapter.getProfileProxy(context, new BluetoothProfile.ServiceListener() {
            @Override public void onServiceConnected(int profile, BluetoothProfile proxy) {
                if (!active || session != generation) {
                    sessionAdapter.closeProfileProxy(profile, proxy);
                    return;
                }
                mHidDevice = (BluetoothHidDevice) proxy;
                HidConsts.HidDevice = mHidDevice;
                registerHid(context, session);
            }
            @Override public void onServiceDisconnected(int profile) {
                if (session != generation) return;
                // The binder is already gone: do not call unregisterApp() on it.
                mHidDevice = null;
                HidConsts.HidDevice = null;
                isRegister = false;
                registrationPending = false;
                clearConnection();
            }
        }, BluetoothProfile.HID_DEVICE);
        if (!requested) active = false;
    }

    private static void registerHid(Context context, int session) {
        if (Build.VERSION.SDK_INT >= 31 && context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED) {
            registrationPending = false;
            clearConnection();
            return;
        }
        registrationPending = true;
        BluetoothHidDeviceAppSdpSettings sdp = new BluetoothHidDeviceAppSdpSettings(
            HidConsts.NAME, HidConsts.DESCRIPTION, HidConsts.PROVIDER,
            BluetoothHidDevice.SUBCLASS1_COMBO, HidConsts.Descriptor);
        boolean registrationAccepted = mHidDevice.registerApp(sdp, null, null, context.getMainExecutor(),
            new BluetoothHidDevice.Callback() {
                @Override public void onAppStatusChanged(BluetoothDevice device, boolean registered) {
                    if (session != generation) return;
                    registrationPending = false;
                    isRegister = registered;
                    if (!registered) clearConnection();
                }
                @Override public void onConnectionStateChanged(BluetoothDevice device, int state) {
                    if (session != generation) return;
                    ConnectionStateChangeListener listener = connectionStateChangeListener;
                    if (state == BluetoothProfile.STATE_CONNECTED) {
                        mDevice = device;
                        _connected = true;
                        HidConsts.releaseAll();
                        if (listener != null) listener.onConnected();
                    } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                        clearConnection();
                    } else if (state == BluetoothProfile.STATE_CONNECTING && listener != null) {
                        listener.onConnecting();
                    }
                }
            });
        if (!registrationAccepted) registrationPending = false;
    }

    public static boolean isConnected() { return _connected; }

    private static void clearConnection() {
        _connected = false;
        mDevice = null;
        HidConsts.clearReports();
        ConnectionStateChangeListener listener = connectionStateChangeListener;
        if (listener != null) listener.onDisConnected();
    }

    public static void unregisterApp() {
        active = false;
        generation++;
        BluetoothHidDevice hid = mHidDevice;
        mHidDevice = null;
        HidConsts.HidDevice = null;
        isRegister = false;
        registrationPending = false;
        clearConnection();
        if (hid != null && adapter != null) {
            try { hid.unregisterApp(); }
            catch (SecurityException e) { Log.w(TAG, "Bluetooth permission revoked", e); }
            finally { adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, hid); }
        }
    }
}
