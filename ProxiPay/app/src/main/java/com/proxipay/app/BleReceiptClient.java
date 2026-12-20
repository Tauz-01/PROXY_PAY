package com.proxipay.app;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothStatusCodes;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.util.Log;

import androidx.core.content.ContextCompat;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.UUID;

/**
 * Minimal BLE central used by the tap flow.
 *
 * <p>While a tap is armed it connects to the ProxiPay terminal, writes the
 * single-use token to the TOKEN characteristic, and waits for the terminal to
 * notify a compact payment receipt on the RECEIPT characteristic. That lets the
 * phone show the result immediately, even when the phone itself has no internet
 * (the terminal still talks to the backend).
 *
 * <p>The token JSON also carries a random {@code nonce}; the terminal echoes it
 * in the receipt and receipts with a different nonce are ignored.
 *
 * <p>Every failure is non-fatal: the caller keeps its HTTP polling fallback.
 */
public final class BleReceiptClient {

    private static final String TAG = "ProxiPayBle";

    public static final UUID SERVICE_UUID =
            UUID.fromString("a1b2c3d4-0001-4a5b-8c9d-000000000001");
    public static final UUID TOKEN_UUID =
            UUID.fromString("a1b2c3d4-0002-4a5b-8c9d-000000000001");
    public static final UUID RECEIPT_UUID =
            UUID.fromString("a1b2c3d4-0003-4a5b-8c9d-000000000001");
    private static final UUID CCCD_UUID =
            UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    /** Minimum ATT MTU needed to write the token JSON in one operation. */
    private static final int MIN_MTU = 100;
    private static final int REQUESTED_MTU = 247;

    public interface Listener {
        /** Main thread. Only delivered for a receipt matching this session's nonce. */
        void onReceipt(Receipt receipt);

        /**
         * Main thread. The terminal tapped a hardware card and asks this phone
         * to approve the charge ({@code requestId} must be echoed back with the
         * token).
         */
        void onApprovalRequest(String requestId, String uid, double amount);

        /** Main thread. Human-readable progress, for logs/hints. */
        void onState(String state);

        /** Main thread. Non-fatal problem; polling fallback still applies. */
        void onError(String message);
    }

    public static final class Receipt {
        public String status = "";
        public String message = "";
        public String terminal = "";
        public String reference = "";
        public String nonce = "";
        public double amount;
        public double balance;
        public boolean hasBalance;

        public boolean isSuccess() {
            return "SUCCESS".equalsIgnoreCase(status);
        }
    }

    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());

    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic tokenCharacteristic;
    private BluetoothGattCharacteristic receiptCharacteristic;
    /** Token queued before the notification subscription is ready. */
    private byte[] pendingTokenPayload;
    private boolean notificationsReady;
    private String nonce = "";
    private volatile boolean stopped;
    private volatile boolean connected;
    private int negotiatedMtu = 23;
    private boolean errorReported;

    public BleReceiptClient(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    public static String[] requiredPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return new String[]{
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT
            };
        }
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    public static boolean hasPermissions(Context context) {
        for (String permission : requiredPermissions()) {
            if (ContextCompat.checkSelfPermission(context, permission)
                    != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        return true;
    }

    /**
     * Starts scanning and subscribes to terminal messages. The terminal may
     * then send approval requests, and {@link #sendToken} can answer them.
     */
    public void connect() {
        stopped = false;
        errorReported = false;
        notificationsReady = false;
        if (nonce.isEmpty()) nonce = randomHex(8);

        if (!hasPermissions(context)) {
            fail("Bluetooth permission not granted");
            return;
        }
        BluetoothManager manager =
                (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = manager == null ? null : manager.getAdapter();
        if (adapter == null) {
            fail("This device has no Bluetooth");
            return;
        }
        if (!adapter.isEnabled()) {
            fail("Bluetooth is off");
            return;
        }
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) {
            fail("Bluetooth scanner unavailable");
            return;
        }

        ScanFilter filter = new ScanFilter.Builder()
                .setServiceUuid(new ParcelUuid(SERVICE_UUID))
                .build();
        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build();
        scanner.startScan(Collections.singletonList(filter), settings, scanCallback);
        state("Looking for the terminal over Bluetooth...");
    }

    /**
     * Sends a payment token to the terminal, or queues it until the
     * notification subscription is ready.
     *
     * @param maxAmount the token's authorization cap
     * @param amount    the amount the customer actually entered (the terminal
     *                  charges this, and the backend rejects it if it exceeds
     *                  {@code maxAmount})
     * @param requestId the approval request this answers, or null for a normal tap
     */
    public void sendToken(String token, double maxAmount, double amount, String requestId) {
        if (token == null || token.isEmpty()) return;
        String json = "{\"token\":\"" + token + "\",\"maxAmount\":" + maxAmount
                + ",\"amount\":" + amount
                + (requestId == null || requestId.isEmpty()
                        ? "" : ",\"requestId\":\"" + requestId + "\"")
                + ",\"nonce\":\"" + nonce + "\"}";
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);
        if (notificationsReady && tokenCharacteristic != null && gatt != null) {
            writeCharacteristic(gatt, tokenCharacteristic, payload);
        } else {
            pendingTokenPayload = payload;
        }
    }

    /** Releases the scan/connection. Safe to call more than once. */
    public void stop() {
        stopped = true;
        connected = false;
        if (scanner != null && hasPermissions(context)) {
            try {
                scanner.stopScan(scanCallback);
            } catch (Exception ignored) {
            }
        }
        scanner = null;
        if (gatt != null) {
            try {
                gatt.disconnect();
                gatt.close();
            } catch (Exception ignored) {
            }
        }
        gatt = null;
        tokenCharacteristic = null;
        receiptCharacteristic = null;
    }

    // ---------- scanning ----------

    private final ScanCallback scanCallback = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            if (stopped || gatt != null) return;
            BluetoothDevice device = result.getDevice();
            if (device == null) return;
            try {
                scanner.stopScan(this);
            } catch (Exception ignored) {
            }
            state("Terminal found, connecting...");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                gatt = device.connectGatt(context, false, gattCallback,
                        BluetoothDevice.TRANSPORT_LE);
            } else {
                gatt = device.connectGatt(context, false, gattCallback);
            }
        }

        @Override
        public void onScanFailed(int errorCode) {
            fail("Bluetooth scan failed (" + errorCode + ")");
        }
    };

    // ---------- GATT ----------

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (stopped) return;
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connected = true;
                state("Connected, negotiating...");
                g.requestMtu(REQUESTED_MTU);
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                connected = false;
                if (!stopped) {
                    fail("Terminal disconnected before confirming");
                }
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
            if (stopped) return;
            negotiatedMtu = mtu;
            g.discoverServices();
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            if (stopped || status != BluetoothGatt.GATT_SUCCESS) {
                if (!stopped) fail("Could not read terminal services");
                return;
            }
            BluetoothGattService service = g.getService(SERVICE_UUID);
            if (service == null) {
                fail("Terminal service not found");
                return;
            }
            tokenCharacteristic = service.getCharacteristic(TOKEN_UUID);
            receiptCharacteristic = service.getCharacteristic(RECEIPT_UUID);
            if (tokenCharacteristic == null || receiptCharacteristic == null) {
                fail("Terminal characteristics not found");
                return;
            }
            if (!g.setCharacteristicNotification(receiptCharacteristic, true)) {
                fail("Could not subscribe to terminal receipts");
                return;
            }
            BluetoothGattDescriptor descriptor =
                    receiptCharacteristic.getDescriptor(CCCD_UUID);
            if (descriptor == null) {
                fail("Terminal receipt descriptor missing");
                return;
            }
            writeDescriptor(g, descriptor,
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor descriptor,
                                      int status) {
            if (stopped) return;
            if (status != BluetoothGatt.GATT_SUCCESS) {
                fail("Could not enable terminal notifications");
                return;
            }
            if (negotiatedMtu < MIN_MTU) {
                fail("Bluetooth link too small (" + negotiatedMtu + " bytes)");
                return;
            }
            notificationsReady = true;
            if (pendingTokenPayload != null) {
                byte[] payload = pendingTokenPayload;
                pendingTokenPayload = null;
                writeCharacteristic(g, tokenCharacteristic, payload);
            }
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g,
                                          BluetoothGattCharacteristic characteristic,
                                          int status) {
            if (stopped) return;
            if (status == BluetoothGatt.GATT_SUCCESS && TOKEN_UUID.equals(characteristic.getUuid())) {
                state("Payment sent to terminal, waiting for confirmation...");
            }
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g,
                                            BluetoothGattCharacteristic characteristic) {
            handleReceipt(characteristic.getValue());
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g,
                                            BluetoothGattCharacteristic characteristic,
                                            byte[] value) {
            handleReceipt(value);
        }
    };

    private void handleReceipt(byte[] value) {
        if (stopped || value == null || value.length == 0) return;
        try {
            JSONObject o = new JSONObject(new String(value, StandardCharsets.UTF_8));
            if ("APPROVAL_REQUEST".equals(o.optString("type", ""))) {
                final String requestId = o.optString("requestId", "");
                final String uid = o.optString("uid", "");
                final double amount = o.optDouble("amount", 0);
                main.post(() -> {
                    if (!stopped) listener.onApprovalRequest(requestId, uid, amount);
                });
                return;
            }
            Receipt receipt = new Receipt();
            receipt.status = o.optString("status", "");
            receipt.message = o.optString("message", "");
            receipt.terminal = o.optString("terminal", "");
            receipt.reference = o.optString("reference", "");
            receipt.nonce = o.optString("nonce", "");
            receipt.amount = o.optDouble("amount", 0);
            receipt.hasBalance = o.has("balance");
            receipt.balance = o.optDouble("balance", 0);
            // Ignore unsolicited/stale receipts from another session.
            if (!nonce.equals(receipt.nonce)) return;
            main.post(() -> {
                if (!stopped) listener.onReceipt(receipt);
            });
        } catch (Exception e) {
            Log.w(TAG, "Bad receipt", e);
        }
    }

    // ---------- API-level compatibility helpers ----------

    private static boolean writeDescriptor(BluetoothGatt gatt,
                                           BluetoothGattDescriptor descriptor,
                                           byte[] value) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return gatt.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS;
        }
        descriptor.setValue(value);
        return gatt.writeDescriptor(descriptor);
    }

    private static boolean writeCharacteristic(BluetoothGatt gatt,
                                               BluetoothGattCharacteristic characteristic,
                                               byte[] value) {
        if (characteristic == null) return false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return gatt.writeCharacteristic(characteristic, value,
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS;
        }
        characteristic.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        characteristic.setValue(value);
        return gatt.writeCharacteristic(characteristic);
    }

    // ---------- listener helpers ----------

    private void state(String message) {
        Log.d(TAG, message);
        main.post(() -> {
            if (!stopped) listener.onState(message);
        });
    }

    private void fail(String message) {
        Log.w(TAG, message);
        if (errorReported) return;
        errorReported = true;
        main.post(() -> {
            if (!stopped) listener.onError(message);
        });
    }

    private static String randomHex(int bytes) {
        byte[] data = new byte[bytes];
        new SecureRandom().nextBytes(data);
        StringBuilder sb = new StringBuilder(bytes * 2);
        for (byte b : data) sb.append(String.format("%02x", b & 0xFF));
        return sb.toString();
    }
}
