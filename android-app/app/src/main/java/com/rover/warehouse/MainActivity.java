package com.rover.warehouse;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public class MainActivity extends Activity {

    private static final int REQ_BT_PERMS = 101;
    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    private WebView webView;
    private BluetoothSocket btSocket;
    private OutputStream btOut;
    private volatile boolean reading = false;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        webView = new WebView(this);
        setContentView(webView);

        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);

        webView.setWebViewClient(new WebViewClient());
        webView.addJavascriptInterface(new BtBridge(), "AndroidBT");

        webView.loadUrl("file:///android_asset/index.html");
    }

    private boolean ensureBtPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(
                        new String[]{Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN},
                        REQ_BT_PERMS
                );
                return false;
            }
        }
        return true;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_BT_PERMS && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            showPairedDevicesPicker();
        }
    }

    public class BtBridge {
        @JavascriptInterface
        public void pickAndConnect() {
            runOnUiThread(() -> {
                if (ensureBtPermission()) {
                    showPairedDevicesPicker();
                }
            });
        }

        @JavascriptInterface
        public void send(final String cmd) {
            new Thread(() -> {
                try {
                    OutputStream out = btOut;
                    if (out != null) {
                        out.write(cmd.getBytes(StandardCharsets.UTF_8));
                        out.flush();
                    }
                } catch (Exception ignored) {
                    notifyDisconnected();
                }
            }).start();
        }

        @JavascriptInterface
        public void disconnect() {
            closeSocket();
            notifyDisconnected();
        }
    }

    @SuppressLint("MissingPermission")
    private void showPairedDevicesPicker() {
        BluetoothManager mgr = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = (mgr != null) ? mgr.getAdapter() : BluetoothAdapter.getDefaultAdapter();

        if (adapter == null || !adapter.isEnabled()) {
            Toast.makeText(this, "Please turn ON Bluetooth on your phone first!", Toast.LENGTH_LONG).show();
            return;
        }

        Set<BluetoothDevice> bonded = adapter.getBondedDevices();
        if (bonded == null || bonded.isEmpty()) {
            Toast.makeText(this, "Pair your HC-05 / HC-06 in Android Bluetooth Settings first (PIN 1234 or 0000)!", Toast.LENGTH_LONG).show();
            return;
        }

        final List<BluetoothDevice> devices = new ArrayList<>(bonded);
        String[] labels = new String[devices.size()];
        for (int i = 0; i < devices.size(); i++) {
            BluetoothDevice d = devices.get(i);
            String name = (d.getName() != null) ? d.getName() : "Bluetooth Device";
            labels[i] = name + "  [" + d.getAddress() + "]";
        }

        new AlertDialog.Builder(this)
                .setTitle("Select Robot Bluetooth (HC-05)")
                .setItems(labels, (dialog, which) -> connectToDevice(devices.get(which)))
                .setNegativeButton("Cancel", null)
                .show();
    }

    @SuppressLint("MissingPermission")
    private void connectToDevice(final BluetoothDevice device) {
        Toast.makeText(this, "Connecting to " + device.getName() + "...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            closeSocket();
            try {
                BluetoothSocket sock = device.createRfcommSocketToServiceRecord(SPP_UUID);
                sock.connect();
                btSocket = sock;
                btOut = sock.getOutputStream();
                reading = true;

                final String safeName = (device.getName() != null) ? device.getName().replace("'", "") : "HC-05";
                runOnUiThread(() -> {
                    Toast.makeText(MainActivity.this, "Connected to " + safeName + "!", Toast.LENGTH_SHORT).show();
                    webView.evaluateJavascript("if(window.onAndroidBtConnected) window.onAndroidBtConnected('" + safeName + "');", null);
                });

                // Background reader thread for DONE:RUN / DONE:PUMP replies from Arduino
                BufferedReader reader = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
                String line;
                while (reading && (line = reader.readLine()) != null) {
                    final String clean = line.replace("\\", "\\\\").replace("'", "\\'");
                    runOnUiThread(() -> webView.evaluateJavascript(
                            "if(window.onAndroidBtRx) window.onAndroidBtRx('" + clean + "');", null
                    ));
                }
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(
                        MainActivity.this,
                        "Bluetooth connection failed: " + e.getMessage(),
                        Toast.LENGTH_LONG
                ).show());
                notifyDisconnected();
            }
        }).start();
    }

    private void notifyDisconnected() {
        runOnUiThread(() -> webView.evaluateJavascript(
                "if(window.onAndroidBtDisconnected) window.onAndroidBtDisconnected();", null
        ));
    }

    private void closeSocket() {
        reading = false;
        try {
            if (btOut != null) btOut.close();
        } catch (Exception ignored) {}
        try {
            if (btSocket != null) btSocket.close();
        } catch (Exception ignored) {}
        btOut = null;
        btSocket = null;
    }

    @Override
    protected void onDestroy() {
        closeSocket();
        super.onDestroy();
    }
}
