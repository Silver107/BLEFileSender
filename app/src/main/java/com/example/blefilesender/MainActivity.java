\
    package com.example.blefilesender;

    import android.Manifest;
    import android.app.Activity;
    import android.bluetooth.*;
    import android.bluetooth.le.*;
    import android.content.*;
    import android.content.pm.PackageManager;
    import android.database.Cursor;
    import android.net.Uri;
    import android.os.*;
    import android.provider.OpenableColumns;
    import android.util.Log;
    import android.view.View;
    import android.widget.*;
    import androidx.annotation.NonNull;
    import androidx.appcompat.app.AppCompatActivity;
    import androidx.core.app.ActivityCompat;
    import androidx.core.content.ContextCompat;

    import java.io.*;
    import java.nio.ByteBuffer;
    import java.util.*;

    public class MainActivity extends AppCompatActivity {
        private static final String TAG = "BLEFileSender";
        private static final int REQUEST_PERMISSIONS = 100;
        private static final int REQUEST_FILE = 101;

        private EditText editServiceUUID, editCharUUID;
        private Button btnScan, btnSelectFile, btnSend;
        private ListView deviceList;
        private TextView tvLog, tvSelectedFile;

        private BluetoothAdapter bluetoothAdapter;
        private BluetoothLeScanner scanner;
        private ScanCallback scanCallback;
        private final List<BluetoothDevice> foundDevices = new ArrayList<>();
        private ArrayAdapter<String> deviceListAdapter;

        private BluetoothGatt bluetoothGatt;
        private BluetoothGattCharacteristic writeCharacteristic;

        private Uri selectedFileUri = null;
        private String selectedFileName = null;

        private File logFile;

        @Override
        protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            setContentView(R.layout.activity_main);

            editServiceUUID = findViewById(R.id.editServiceUUID);
            editCharUUID = findViewById(R.id.editCharUUID);
            btnScan = findViewById(R.id.btnScan);
            btnSelectFile = findViewById(R.id.btnSelectFile);
            btnSend = findViewById(R.id.btnSend);
            deviceList = findViewById(R.id.deviceList);
            tvLog = findViewById(R.id.tvLog);
            tvSelectedFile = findViewById(R.id.tvSelectedFile);

            deviceListAdapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<String>());
            deviceList.setAdapter(deviceListAdapter);

            BluetoothManager manager = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
            bluetoothAdapter = manager.getAdapter();
            scanner = bluetoothAdapter != null ? bluetoothAdapter.getBluetoothLeScanner() : null;

            logFile = new File(Environment.getExternalStorageDirectory(), "ble_log.txt");

            btnScan.setOnClickListener(v -> {
                if (!checkAndRequestPermissions()) return;
                startScan();
            });

            btnSelectFile.setOnClickListener(v -> openFilePicker());

            btnSend.setOnClickListener(v -> {
                if (writeCharacteristic == null || bluetoothGatt == null) {
                    appendLog("Not connected to a device or characteristic not set.");
                    return;
                }
                if (selectedFileUri == null) {
                    appendLog("No file selected.");
                    return;
                }
                new Thread(() -> {
                    try {
                        sendFileChunks(selectedFileUri);
                    } catch (Exception e) {
                        appendLog("Send error: " + e.getMessage());
                        Log.e(TAG, "sendFileChunks", e);
                    }
                }).start();
            });

            deviceList.setOnItemClickListener((parent, view, position, id) -> {
                BluetoothDevice device = foundDevices.get(position);
                appendLog("Connecting to " + device.getAddress());
                connectDevice(device);
            });

            // default sample UUIDs (user can edit)
            editServiceUUID.setText("0000FFE0-0000-1000-8000-00805F9B34FB");
            editCharUUID.setText("0000FFE1-0000-1000-8000-00805F9B34FB");
        }

        private boolean checkAndRequestPermissions() {
            List<String> perms = new ArrayList<>();
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED)
                perms.add(Manifest.permission.BLUETOOTH_SCAN);
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
                perms.add(Manifest.permission.BLUETOOTH_CONNECT);
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
                perms.add(Manifest.permission.ACCESS_FINE_LOCATION);
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
                perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
                perms.add(Manifest.permission.READ_EXTERNAL_STORAGE);

            if (!perms.isEmpty()) {
                ActivityCompat.requestPermissions(this, perms.toArray(new String[0]), REQUEST_PERMISSIONS);
                return false;
            }
            return true;
        }

        private void startScan() {
            if (scanner == null) {
                appendLog("Bluetooth LE not supported or adapter null.");
                return;
            }
            appendLog("Starting scan...");
            foundDevices.clear();
            deviceListAdapter.clear();

            scanCallback = new ScanCallback() {
                @Override
                public void onScanResult(int callbackType, ScanResult result) {
                    BluetoothDevice dev = result.getDevice();
                    if (dev == null) return;
                    String key = dev.getAddress();
                    boolean exists = false;
                    for (BluetoothDevice d : foundDevices) if (d.getAddress().equals(key)) { exists = true; break; }
                    if (!exists) {
                        foundDevices.add(dev);
                        String name = dev.getName();
                        deviceListAdapter.add((name != null ? name : "Unknown") + " (" + dev.getAddress() + ")");
                        appendLog("Found device: " + (name != null ? name : "Unknown") + " - " + dev.getAddress());
                    }
                }

                @Override
                public void onScanFailed(int errorCode) {
                    appendLog("Scan failed: " + errorCode);
                }
            };

            scanner.startScan(scanCallback);
            // stop after 10s
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                if (scanner != null) {
                    try {
                        scanner.stopScan(scanCallback);
                        appendLog("Scan stopped.");
                    } catch (Exception e) {
                        appendLog("Error stopping scan: " + e.getMessage());
                    }
                }
            }, 10000);
        }

        private void connectDevice(BluetoothDevice device) {
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                appendLog("No BLUETOOTH_CONNECT permission.");
                return;
            }

            if (bluetoothGatt != null) {
                try { bluetoothGatt.close(); } catch (Exception e) {}
                bluetoothGatt = null;
                writeCharacteristic = null;
            }

            appendLog("Connecting...");
            bluetoothGatt = device.connectGatt(this, false, gattCallback);
        }

        private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
            @Override
            public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    appendLog("Connected, discovering services...");
                    gatt.discoverServices();
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    appendLog("Disconnected.");
                    writeCharacteristic = null;
                } else {
                    appendLog("Connection state changed: " + newState);
                }
            }

            @Override
            public void onServicesDiscovered(BluetoothGatt gatt, int status) {
                appendLog("Services discovered, status=" + status);
                String svc = editServiceUUID.getText().toString().trim();
                String chr = editCharUUID.getText().toString().trim();
                try {
                    UUID serviceUuid = UUID.fromString(svc);
                    UUID charUuid = UUID.fromString(chr);
                    BluetoothGattService service = gatt.getService(serviceUuid);
                    if (service != null) {
                        BluetoothGattCharacteristic ch = service.getCharacteristic(charUuid);
                        if (ch != null) {
                            writeCharacteristic = ch;
                            writeCharacteristic.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
                            appendLog("Characteristic found and ready.");
                        } else {
                            appendLog("Characteristic UUID not found in service.");
                        }
                    } else {
                        appendLog("Service UUID not found.");
                    }
                } catch (IllegalArgumentException e) {
                    appendLog("Invalid UUID format. Use full UUID string.");
                }
            }

            @Override
            public void onCharacteristicWrite(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic, int status) {
                appendLog("Characteristic write status: " + status);
            }
        };

        private void openFilePicker() {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            startActivityForResult(intent, REQUEST_FILE);
        }

        @Override
        protected void onActivityResult(int requestCode, int resultCode, Intent data) {
            super.onActivityResult(requestCode, resultCode, data);
            if (requestCode == REQUEST_FILE && resultCode == Activity.RESULT_OK) {
                if (data != null) {
                    selectedFileUri = data.getData();
                    selectedFileName = queryName(selectedFileUri);
                    tvSelectedFile.setText("Selected: " + selectedFileName);
                    appendLog("File selected: " + selectedFileName + " -> " + selectedFileUri.toString());
                    // persist permission
                    final int takeFlags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    getContentResolver().takePersistableUriPermission(selectedFileUri, takeFlags);
                }
            }
        }

        private String queryName(Uri uri) {
            String result = null;
            if (uri == null) return "unknown";
            Cursor cursor = null;
            try {
                cursor = getContentResolver().query(uri, null, null, null, null);
                if (cursor != null && cursor.moveToFirst()) {
                    int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (idx >= 0) result = cursor.getString(idx);
                }
            } catch (Exception e) {
                appendLog("queryName error: " + e.getMessage());
            } finally {
                if (cursor != null) cursor.close();
            }
            return result != null ? result : "unknown";
        }

        private void sendFileChunks(Uri uri) throws IOException, InterruptedException {
            appendLog("Preparing to send file...");
            InputStream ins = getContentResolver().openInputStream(uri);
            if (ins == null) {
                appendLog("Cannot open file input stream.");
                return;
            }
            // get size (best effort)
            long total = -1;
            Cursor cursor = getContentResolver().query(uri, null, null, null, null);
            if (cursor != null) {
                int idx = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (idx >= 0 && cursor.moveToFirst()) {
                    total = cursor.getLong(idx);
                }
                cursor.close();
            }

            int chunkSize = 20;
            byte[] buffer = new byte[chunkSize];
            int read;
            long sent = 0;
            while ((read = ins.read(buffer)) > 0) {
                byte[] payload = Arrays.copyOf(buffer, read);
                writeCharacteristic.setValue(payload);
                final boolean ok = bluetoothGatt.writeCharacteristic(writeCharacteristic);
                appendLog("Wrote chunk size=" + read + " -> write() returned " + ok);
                // wait for callback or small sleep
                Thread.sleep(30);
                sent += read;
                if (total > 0) {
                    appendLog(String.format(Locale.US, "Progress: %d/%d bytes", sent, total));
                } else {
                    appendLog(String.format(Locale.US, "Progress: %d bytes sent", sent));
                }
            }
            ins.close();
            appendLog("File send finished, total bytes: " + sent);
        }

        private void appendLog(final String s) {
            Log.d(TAG, s);
            runOnUiThread(() -> {
                tvLog.append("\n" + s);
                // auto-scroll
                final int scrollAmount = tvLog.getLayout() != null ? tvLog.getLayout().getLineTop(tvLog.getLineCount()) - tvLog.getHeight() : 0;
                if (scrollAmount > 0) tvLog.scrollTo(0, scrollAmount);
            });
            // also write to file (append)
            try {
                writeLogToFile(s + "\n");
            } catch (Exception e) {
                Log.e(TAG, "writeLogToFile", e);
            }
        }

        private void writeLogToFile(String text) {
            try {
                if (logFile != null) {
                    FileOutputStream fos = new FileOutputStream(logFile, true);
                    fos.write((new Date().toString() + " " + text).getBytes());
                    fos.close();
                }
            } catch (Exception e) {
                Log.e(TAG, "Failed to write log file: " + e.getMessage());
            }
        }

        @Override
        public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
            super.onRequestPermissionsResult(requestCode, permissions, grantResults);
            if (requestCode == REQUEST_PERMISSIONS) {
                boolean ok = true;
                for (int r : grantResults) if (r != PackageManager.PERMISSION_GRANTED) ok = false;
                if (!ok) {
                    appendLog("Missing required permissions.");
                } else {
                    appendLog("Permissions granted.");
                    startScan();
                }
            }
        }
    }
