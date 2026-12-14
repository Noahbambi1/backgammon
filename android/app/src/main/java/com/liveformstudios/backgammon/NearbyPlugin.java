package com.liveformstudios.backgammon;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattServer;
import android.bluetooth.BluetoothGattServerCallback;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothStatusCodes;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.view.WindowManager;

import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Nearby play over Bluetooth LE. The host phone runs a GATT server and advertises a "table" with the
 * player's name (in manufacturer data 0xFFFF of the scan response, since Android cannot set a per-app
 * advertised name); the joining phone scans, connects and subscribes. Messages are UTF-8 strings in
 * chunks of one flag byte (1 = last chunk) plus payload. Twin of ios/App/App/NearbyPlugin.swift;
 * JS side is js/nearby.js. All Bluetooth state is touched only on the main thread.
 */
@SuppressLint("MissingPermission")
@CapacitorPlugin(
    name = "Nearby",
    permissions = {
        @Permission(alias = "ble", strings = { Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE }),
        @Permission(alias = "location", strings = { Manifest.permission.ACCESS_FINE_LOCATION })
    }
)
public class NearbyPlugin extends Plugin {
    static final UUID SERVICE = UUID.fromString("2F13836F-FEAE-46C5-BA30-DDB58D318613");
    static final UUID TO_HOST = UUID.fromString("2B553C67-6CA3-4328-8A19-B70F1F9F4FC9");
    static final UUID TO_GUEST = UUID.fromString("CB96FABE-4667-4D93-B022-F10D6F0E9BE2");
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    static final int NAME_ID = 0xFFFF;

    private final Handler main = new Handler(Looper.getMainLooper());
    private BluetoothManager bm;
    private BluetoothAdapter adapter;
    private BroadcastReceiver stateReceiver;

    // host
    private BluetoothGattServer server;
    private BluetoothGattCharacteristic notifyChar;
    private BluetoothDevice guest;
    private int serverMtu = 23;
    private final ArrayDeque<byte[]> outQueue = new ArrayDeque<>();
    private boolean notifying = false;
    private PluginCall hostCall;
    private String hostName;

    // guest
    private BluetoothLeScanner scanner;
    private boolean scanning = false;
    private final Map<String, BluetoothDevice> seen = new HashMap<>();
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic writeChar;
    private int clientMtu = 23;
    private boolean ready = false;
    private final ArrayDeque<byte[]> writeQueue = new ArrayDeque<>();
    private boolean writing = false;

    private java.io.ByteArrayOutputStream inBuf = new java.io.ByteArrayOutputStream();

    @Override
    public void load() {
        bm = (BluetoothManager) getContext().getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm == null ? null : bm.getAdapter();
        stateReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                main.post(() -> {
                    String s = stateName();
                    JSObject o = new JSObject(); o.put("state", s); notifyListeners("state", o);
                    if (!"on".equals(s)) { boolean was = guest != null || ready; stopAll(); if (was) emitDown("Bluetooth " + s); }
                });
            }
        };
        getContext().registerReceiver(stateReceiver, new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED));
    }

    @Override
    protected void handleOnDestroy() {
        try { getContext().unregisterReceiver(stateReceiver); } catch (Exception ignored) {}
        stopAll();
    }

    // ---------- permissions ----------

    private String permAlias() { return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? "ble" : "location"; }
    private boolean hasPerms() { return getPermissionState(permAlias()) == PermissionState.GRANTED; }

    /** Returns true if the call may go ahead now; otherwise asks for permission and re-runs it after. */
    private boolean ensure(PluginCall call) {
        if (adapter == null) { call.reject("Bluetooth LE is not supported", "unsupported"); return false; }
        if (!hasPerms()) { requestPermissionForAlias(permAlias(), call, "permsDone"); return false; }
        if (!adapter.isEnabled()) { call.reject("Bluetooth is off", "off"); return false; }
        return true;
    }

    @PermissionCallback
    private void permsDone(PluginCall call) {
        if (!hasPerms()) { call.reject("Bluetooth permission denied", "unauthorized"); return; }
        switch (call.getMethodName()) {
            case "host": host(call); break;
            case "scan": scan(call); break;
            case "connect": connect(call); break;
            default: call.resolve();
        }
    }

    private String stateName() {
        if (adapter == null) return "unsupported";
        if (!adapter.isEnabled()) return "off";
        return "on";
    }

    // ---------- JS methods ----------

    @PluginMethod
    public void state(PluginCall call) {
        JSObject o = new JSObject();
        String s = stateName();
        if ("on".equals(s) && !hasPerms() && getPermissionState(permAlias()) == PermissionState.DENIED) s = "unauthorized";
        o.put("state", s);
        call.resolve(o);
    }

    @PluginMethod
    public void host(PluginCall call) {
        if (!ensure(call)) return;
        String name = call.getString("name", "Player");
        main.post(() -> {
            stopAll();
            hostName = name;
            hostCall = call;
            server = bm.openGattServer(getContext(), serverCb);
            if (server == null) { failHost("Could not start Bluetooth"); return; }
            BluetoothGattService svc = new BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY);
            BluetoothGattCharacteristic toHost = new BluetoothGattCharacteristic(TO_HOST, BluetoothGattCharacteristic.PROPERTY_WRITE, BluetoothGattCharacteristic.PERMISSION_WRITE);
            notifyChar = new BluetoothGattCharacteristic(TO_GUEST, BluetoothGattCharacteristic.PROPERTY_NOTIFY, BluetoothGattCharacteristic.PERMISSION_READ);
            notifyChar.addDescriptor(new BluetoothGattDescriptor(CCCD, BluetoothGattDescriptor.PERMISSION_READ | BluetoothGattDescriptor.PERMISSION_WRITE));
            svc.addCharacteristic(toHost);
            svc.addCharacteristic(notifyChar);
            server.addService(svc); // -> onServiceAdded -> advertise
        });
    }

    @PluginMethod
    public void scan(PluginCall call) {
        if (!ensure(call)) return;
        main.post(() -> {
            scanner = adapter.getBluetoothLeScanner();
            if (scanner == null) { call.reject("Bluetooth is off", "off"); return; }
            if (scanning) scanner.stopScan(scanCb);
            ScanFilter f = new ScanFilter.Builder().setServiceUuid(new ParcelUuid(SERVICE)).build();
            ScanSettings st = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
            scanner.startScan(Collections.singletonList(f), st, scanCb);
            scanning = true;
            call.resolve();
        });
    }

    @PluginMethod
    public void stopScan(PluginCall call) {
        main.post(() -> { stopScanning(); call.resolve(); });
    }

    @PluginMethod
    public void connect(PluginCall call) {
        if (!ensure(call)) return;
        String id = call.getString("id");
        if (id == null) { call.reject("missing id"); return; }
        main.post(() -> {
            BluetoothDevice d = seen.get(id);
            if (d == null) { try { d = adapter.getRemoteDevice(id); } catch (Exception e) { call.reject("That table is no longer in range"); return; } }
            if (gatt != null && ready && d.getAddress().equals(gatt.getDevice().getAddress())) { emitUp(id); call.resolve(); return; }
            if (gatt != null) { gatt.close(); gatt = null; }
            ready = false; writeChar = null; writeQueue.clear(); writing = false; inBuf.reset();
            gatt = d.connectGatt(getContext(), false, gattCb, BluetoothDevice.TRANSPORT_LE);
            call.resolve();
        });
    }

    @PluginMethod
    public void send(PluginCall call) {
        String s = call.getString("data");
        if (s == null) { call.reject("missing data"); return; }
        byte[] data = s.getBytes(StandardCharsets.UTF_8);
        main.post(() -> {
            if (server != null && guest != null) {
                chunk(data, payload(serverMtu), outQueue); pumpOut(); call.resolve();
            } else if (gatt != null && ready && writeChar != null) {
                chunk(data, payload(clientMtu), writeQueue); pumpWrite(); call.resolve();
            } else call.reject("not connected");
        });
    }

    @PluginMethod
    public void stop(PluginCall call) { main.post(() -> { stopAll(); call.resolve(); }); }

    @PluginMethod
    public void keepAwake(PluginCall call) {
        boolean on = Boolean.TRUE.equals(call.getBoolean("on", false));
        getActivity().runOnUiThread(() -> {
            if (on) getActivity().getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else getActivity().getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            call.resolve();
        });
    }

    // ---------- shared ----------

    /** Bytes of message per chunk: one ATT value (MTU - 3, never above 512) minus our flag byte. */
    private static int payload(int mtu) { return Math.max(19, Math.min(mtu - 3, 512) - 1); }

    private static void chunk(byte[] data, int size, ArrayDeque<byte[]> q) {
        int i = 0;
        do {
            int end = Math.min(i + size, data.length);
            byte[] c = new byte[end - i + 1];
            c[0] = (byte) (end >= data.length ? 1 : 0);
            System.arraycopy(data, i, c, 1, end - i);
            q.add(c);
            i = end;
        } while (i < data.length);
    }

    private void receive(byte[] v) {
        if (v == null || v.length == 0) return;
        inBuf.write(v, 1, v.length - 1);
        if (v[0] == 1) {
            String s = new String(inBuf.toByteArray(), StandardCharsets.UTF_8);
            inBuf.reset();
            JSObject o = new JSObject(); o.put("data", s); notifyListeners("message", o);
        }
    }

    private void emitUp(String id) { JSObject o = new JSObject(); o.put("id", id); notifyListeners("connected", o); }
    private void emitDown(String reason) { JSObject o = new JSObject(); o.put("reason", reason); notifyListeners("disconnected", o); }

    private void stopScanning() {
        if (scanning && scanner != null) { try { scanner.stopScan(scanCb); } catch (Exception ignored) {} }
        scanning = false;
    }

    private void stopAll() {
        BluetoothLeAdvertiser adv = adapter == null ? null : adapter.getBluetoothLeAdvertiser();
        if (adv != null) { try { adv.stopAdvertising(advCb); } catch (Exception ignored) {} }
        if (server != null) { try { server.close(); } catch (Exception ignored) {} }
        server = null; notifyChar = null; guest = null; outQueue.clear(); notifying = false; hostName = null;
        if (hostCall != null) { hostCall.reject("stopped"); hostCall = null; }
        stopScanning();
        if (gatt != null) { try { gatt.disconnect(); gatt.close(); } catch (Exception ignored) {} }
        gatt = null; writeChar = null; ready = false; writeQueue.clear(); writing = false;
        inBuf.reset();
    }

    private void failHost(String msg) {
        if (hostCall != null) { hostCall.reject(msg); hostCall = null; }
    }

    // ---------- host (GATT server + advertising) ----------

    private void advertise() {
        BluetoothLeAdvertiser adv = adapter.getBluetoothLeAdvertiser();
        if (adv == null) { failHost("This phone cannot host over Bluetooth"); return; }
        byte[] name = hostName.getBytes(StandardCharsets.UTF_8);
        if (name.length > 24) name = java.util.Arrays.copyOf(name, 24);
        AdvertiseSettings st = new AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true).setTimeout(0).build();
        AdvertiseData data = new AdvertiseData.Builder().addServiceUuid(new ParcelUuid(SERVICE)).setIncludeDeviceName(false).build();
        AdvertiseData resp = new AdvertiseData.Builder().addManufacturerData(NAME_ID, name).setIncludeDeviceName(false).build();
        adv.startAdvertising(st, data, resp, advCb);
    }

    private final AdvertiseCallback advCb = new AdvertiseCallback() {
        @Override public void onStartSuccess(AdvertiseSettings s) { main.post(() -> { if (hostCall != null) { hostCall.resolve(); hostCall = null; } }); }
        @Override public void onStartFailure(int code) { main.post(() -> failHost("Could not open the table (Bluetooth error " + code + ")")); }
    };

    private void pumpOut() {
        if (notifying || server == null || guest == null || notifyChar == null || outQueue.isEmpty()) return;
        byte[] next = outQueue.poll();
        notifying = true;
        int rc;
        if (Build.VERSION.SDK_INT >= 33) rc = server.notifyCharacteristicChanged(guest, notifyChar, false, next);
        else { notifyChar.setValue(next); rc = server.notifyCharacteristicChanged(guest, notifyChar, false) ? 0 : -1; }
        if (rc != 0) { notifying = false; outQueue.addFirst(next); main.postDelayed(this::pumpOut, 20); }
    }

    private final BluetoothGattServerCallback serverCb = new BluetoothGattServerCallback() {
        @Override public void onServiceAdded(int status, BluetoothGattService service) {
            main.post(() -> { if (status == BluetoothGatt.GATT_SUCCESS && hostName != null) advertise(); else failHost("Could not start Bluetooth (" + status + ")"); });
        }
        @Override public void onConnectionStateChange(BluetoothDevice d, int status, int newState) {
            main.post(() -> {
                if (newState == BluetoothProfile.STATE_DISCONNECTED && guest != null && guest.getAddress().equals(d.getAddress())) {
                    guest = null; outQueue.clear(); notifying = false; inBuf.reset();
                    emitDown("disconnected");
                }
            });
        }
        @Override public void onMtuChanged(BluetoothDevice d, int mtu) { main.post(() -> serverMtu = mtu); }
        @Override public void onDescriptorWriteRequest(BluetoothDevice d, int requestId, BluetoothGattDescriptor desc, boolean prepared, boolean responseNeeded, int offset, byte[] value) {
            if (responseNeeded && server != null) server.sendResponse(d, requestId, BluetoothGatt.GATT_SUCCESS, 0, null);
            main.post(() -> {
                if (!CCCD.equals(desc.getUuid())) return;
                boolean on = value != null && value.length > 0 && (value[0] & 1) == 1;
                if (on) { guest = d; outQueue.clear(); notifying = false; inBuf.reset(); emitUp(d.getAddress()); }
                else if (guest != null && guest.getAddress().equals(d.getAddress())) { guest = null; emitDown("unsubscribed"); }
            });
        }
        @Override public void onDescriptorReadRequest(BluetoothDevice d, int requestId, int offset, BluetoothGattDescriptor desc) {
            if (server != null) server.sendResponse(d, requestId, BluetoothGatt.GATT_SUCCESS, 0, BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE);
        }
        @Override public void onCharacteristicWriteRequest(BluetoothDevice d, int requestId, BluetoothGattCharacteristic ch, boolean prepared, boolean responseNeeded, int offset, byte[] value) {
            if (responseNeeded && server != null) server.sendResponse(d, requestId, BluetoothGatt.GATT_SUCCESS, 0, null);
            main.post(() -> { if (TO_HOST.equals(ch.getUuid()) && guest != null && guest.getAddress().equals(d.getAddress())) receive(value); });
        }
        @Override public void onNotificationSent(BluetoothDevice d, int status) { main.post(() -> { notifying = false; pumpOut(); }); }
    };

    // ---------- guest (scanner + GATT client) ----------

    private final ScanCallback scanCb = new ScanCallback() {
        @Override public void onScanResult(int type, ScanResult r) {
            main.post(() -> {
                BluetoothDevice d = r.getDevice();
                ScanRecord rec = r.getScanRecord();
                String name = null;
                if (rec != null) {
                    byte[] m = rec.getManufacturerSpecificData(NAME_ID);
                    if (m != null && m.length > 0) name = new String(m, StandardCharsets.UTF_8);
                    if (name == null) name = rec.getDeviceName(); // iPhone hosts advertise a local name
                }
                seen.put(d.getAddress(), d);
                JSObject o = new JSObject();
                o.put("id", d.getAddress()); o.put("name", name == null ? "Player" : name); o.put("rssi", r.getRssi());
                notifyListeners("found", o);
            });
        }
    };

    private void pumpWrite() {
        if (writing || gatt == null || !ready || writeChar == null || writeQueue.isEmpty()) return;
        byte[] next = writeQueue.poll();
        writing = true;
        boolean ok;
        if (Build.VERSION.SDK_INT >= 33) ok = gatt.writeCharacteristic(writeChar, next, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS;
        else { writeChar.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT); writeChar.setValue(next); ok = gatt.writeCharacteristic(writeChar); }
        if (!ok) { writing = false; writeQueue.addFirst(next); main.postDelayed(this::pumpWrite, 20); }
    }

    private final BluetoothGattCallback gattCb = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            main.post(() -> {
                if (g != gatt) { g.close(); return; }
                if (newState == BluetoothProfile.STATE_CONNECTED) { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH); g.requestMtu(247); }
                else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    g.close(); gatt = null; ready = false; writeChar = null; writeQueue.clear(); writing = false; inBuf.reset();
                    emitDown("disconnected (" + status + ")");
                }
            });
        }
        @Override public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
            main.post(() -> { if (g != gatt) return; if (status == BluetoothGatt.GATT_SUCCESS) clientMtu = mtu; g.discoverServices(); });
        }
        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            main.post(() -> {
                if (g != gatt) return;
                BluetoothGattService s = g.getService(SERVICE);
                BluetoothGattCharacteristic n = s == null ? null : s.getCharacteristic(TO_GUEST);
                writeChar = s == null ? null : s.getCharacteristic(TO_HOST);
                BluetoothGattDescriptor cccd = n == null ? null : n.getDescriptor(CCCD);
                if (writeChar == null || cccd == null) { g.disconnect(); return; }
                g.setCharacteristicNotification(n, true);
                if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                else { cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE); g.writeDescriptor(cccd); }
            });
        }
        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            main.post(() -> {
                if (g != gatt) return;
                if (status != BluetoothGatt.GATT_SUCCESS) { g.disconnect(); return; }
                ready = true; writing = false; writeQueue.clear(); inBuf.reset();
                emitUp(g.getDevice().getAddress());
            });
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic ch, byte[] value) {
            main.post(() -> { if (g == gatt && TO_GUEST.equals(ch.getUuid())) receive(value); });
        }
        @SuppressWarnings("deprecation")
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic ch) {
            if (Build.VERSION.SDK_INT >= 33) return; // the 3-argument version above is called instead
            byte[] v = ch.getValue();
            main.post(() -> { if (g == gatt && TO_GUEST.equals(ch.getUuid())) receive(v); });
        }
        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic ch, int status) {
            main.post(() -> { if (g != gatt) return; writing = false; pumpWrite(); });
        }
    };
}
