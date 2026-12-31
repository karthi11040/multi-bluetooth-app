package com.example.multibt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages simultaneous connections to multiple Bluetooth devices (BLE via BluetoothGatt
 * and Classic SPP via RFCOMM BluetoothSocket) from a single Android phone.
 */
@SuppressLint("MissingPermission")
class MultiBluetoothManager(private val context: Context) {

    companion object {
        // Standard Serial Port Profile (SPP) UUID for Classic Bluetooth
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }

    private val bluetoothManager: BluetoothManager? =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager?.adapter
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    // Active concurrent connections keyed by MAC address
    private val activeGatts = ConcurrentHashMap<String, BluetoothGatt>()
    private val activeWritableChars = ConcurrentHashMap<String, BluetoothGattCharacteristic>()
    private val activeSockets = ConcurrentHashMap<String, BluetoothSocket>()
    private val readerJobs = ConcurrentHashMap<String, Job>()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<Map<String, DiscoveredDevice>>(emptyMap())
    val discoveredDevices: StateFlow<Map<String, DiscoveredDevice>> = _discoveredDevices.asStateFlow()

    private val _managedDevices = MutableStateFlow<Map<String, ManagedDevice>>(emptyMap())
    val managedDevices: StateFlow<Map<String, ManagedDevice>> = _managedDevices.asStateFlow()

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    private val bleScanner: BluetoothLeScanner?
        get() = bluetoothAdapter?.bluetoothLeScanner

    val isBluetoothSupported: Boolean
        get() = bluetoothAdapter != null

    val isBluetoothEnabled: Boolean
        get() = bluetoothAdapter?.isEnabled == true

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val address = device.address ?: return
            val name = device.name?.takeIf { it.isNotBlank() } ?: "Unknown BLE Device"
            val entry = DiscoveredDevice(
                address = address,
                name = name,
                type = ConnectionType.BLE,
                rssi = result.rssi,
                isBonded = device.bondState == BluetoothDevice.BOND_BONDED
            )
            _discoveredDevices.update { current ->
                current + (address to entry)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            _isScanning.value = false
            addLog("Scanner", "BLE scan failed with error code $errorCode", isError = true)
        }
    }

    fun loadBondedDevices() {
        val adapter = bluetoothAdapter ?: return
        if (!adapter.isEnabled) return
        val bonded = try {
            adapter.bondedDevices.orEmpty()
        } catch (e: SecurityException) {
            addLog("System", "Missing BLUETOOTH_CONNECT permission", isError = true)
            return
        }

        _discoveredDevices.update { current ->
            val updated = current.toMutableMap()
            for (device in bonded) {
                val type = when (device.type) {
                    BluetoothDevice.DEVICE_TYPE_LE -> ConnectionType.BLE
                    else -> ConnectionType.CLASSIC
                }
                val name = device.name?.takeIf { it.isNotBlank() } ?: "Paired Device"
                updated[device.address] = DiscoveredDevice(
                    address = device.address,
                    name = name,
                    type = type,
                    isBonded = true
                )
            }
            updated
        }
        addLog("System", "Loaded ${bonded.size} paired device(s)")
    }

    fun startScan() {
        val scanner = bleScanner
        if (scanner == null || !isBluetoothEnabled) {
            addLog("Scanner", "Bluetooth is unavailable or disabled", isError = true)
            return
        }
        if (_isScanning.value) return

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        try {
            scanner.startScan(null, settings, scanCallback)
            _isScanning.value = true
            addLog("Scanner", "Started BLE scan")
        } catch (e: SecurityException) {
            addLog("Scanner", "Permission denied for BLE scan", isError = true)
        }
    }

    fun stopScan() {
        if (!_isScanning.value) return
        try {
            bleScanner?.stopScan(scanCallback)
        } catch (_: Exception) {
        }
        _isScanning.value = false
        addLog("Scanner", "Stopped BLE scan")
    }

    fun connect(deviceInfo: DiscoveredDevice) {
        val adapter = bluetoothAdapter ?: return
        val btDevice = try {
            adapter.getRemoteDevice(deviceInfo.address)
        } catch (e: IllegalArgumentException) {
            addLog(deviceInfo.name, "Invalid device address", isError = true)
            return
        }

        updateManagedDevice(
            ManagedDevice(
                address = deviceInfo.address,
                name = deviceInfo.name,
                type = deviceInfo.type,
                state = ConnectionState.CONNECTING,
                rssi = deviceInfo.rssi
            )
        )
        addLog(deviceInfo.name, "Connecting (${deviceInfo.type.label})...")

        if (deviceInfo.type == ConnectionType.BLE) {
            connectBle(btDevice, deviceInfo.name, deviceInfo.rssi)
        } else {
            connectClassic(btDevice, deviceInfo.name)
        }
    }

    private fun connectBle(device: BluetoothDevice, displayName: String, rssi: Int?) {
        activeGatts.remove(device.address)?.close()
        activeWritableChars.remove(device.address)

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                val address = gatt.device.address
                if (status != BluetoothGatt.GATT_SUCCESS && newState != BluetoothProfile.STATE_CONNECTED) {
                    activeGatts.remove(address)
                    activeWritableChars.remove(address)
                    gatt.close()
                    updateManagedDeviceState(
                        address = address,
                        state = ConnectionState.ERROR,
                        errorMessage = "GATT status $status"
                    )
                    addLog(displayName, "BLE error (status $status)", isError = true)
                    return
                }

                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        activeGatts[address] = gatt
                        updateManagedDeviceState(address, ConnectionState.CONNECTED)
                        addLog(displayName, "BLE connected")
                        gatt.discoverServices()
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        activeGatts.remove(address)
                        activeWritableChars.remove(address)
                        gatt.close()
                        updateManagedDeviceState(address, ConnectionState.DISCONNECTED)
                        addLog(displayName, "BLE disconnected")
                    }
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                val address = gatt.device.address
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    val services = gatt.services.orEmpty()
                    // Find first writable characteristic so user can send messages
                    val writable = services.flatMap { it.characteristics.orEmpty() }.firstOrNull { char ->
                        (char.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0 ||
                            (char.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                    }
                    if (writable != null) {
                        activeWritableChars[address] = writable
                    }
                    _managedDevices.update { current ->
                        val existing = current[address] ?: return@update current
                        current + (address to existing.copy(servicesCount = services.size))
                    }
                    addLog(displayName, "Discovered ${services.size} GATT service(s)")
                }
            }

            @Deprecated("Deprecated in API 33")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic
            ) {
                val text = characteristic.value?.decodeToString() ?: return
                val address = gatt.device.address
                _managedDevices.update { current ->
                    val existing = current[address] ?: return@update current
                    current + (address to existing.copy(lastMessage = text))
                }
                addLog(displayName, "RX: $text")
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                val text = value.decodeToString()
                val address = gatt.device.address
                _managedDevices.update { current ->
                    val existing = current[address] ?: return@update current
                    current + (address to existing.copy(lastMessage = text))
                }
                addLog(displayName, "RX: $text")
            }
        }

        val gatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        } else {
            device.connectGatt(context, false, callback)
        }
        if (gatt != null) {
            activeGatts[device.address] = gatt
            updateManagedDevice(
                ManagedDevice(
                    address = device.address,
                    name = displayName,
                    type = ConnectionType.BLE,
                    state = ConnectionState.CONNECTING,
                    rssi = rssi
                )
            )
        }
    }

    private fun connectClassic(device: BluetoothDevice, displayName: String) {
        scope.launch {
            try {
                stopScan()
                val socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                socket.connect()
                activeSockets[device.address] = socket
                updateManagedDeviceState(device.address, ConnectionState.CONNECTED)
                addLog(displayName, "Classic SPP connected")
                startClassicReader(device.address, displayName, socket)
            } catch (e: IOException) {
                updateManagedDeviceState(
                    address = device.address,
                    state = ConnectionState.ERROR,
                    errorMessage = e.message ?: "Connection failed"
                )
                addLog(displayName, "SPP connect failed: ${e.message}", isError = true)
            } catch (e: SecurityException) {
                updateManagedDeviceState(
                    address = device.address,
                    state = ConnectionState.ERROR,
                    errorMessage = "Missing Bluetooth permission"
                )
                addLog(displayName, "Permission denied for SPP", isError = true)
            }
        }
    }

    private fun startClassicReader(address: String, displayName: String, socket: BluetoothSocket) {
        readerJobs[address]?.cancel()
        readerJobs[address] = scope.launch {
            val buffer = ByteArray(1024)
            try {
                val input = socket.inputStream
                while (socket.isConnected) {
                    val bytes = input.read(buffer)
                    if (bytes <= 0) break
                    val text = buffer.copyOf(bytes).decodeToString().trim()
                    if (text.isNotEmpty()) {
                        _managedDevices.update { current ->
                            val existing = current[address] ?: return@update current
                            current + (address to existing.copy(lastMessage = text))
                        }
                        addLog(displayName, "RX: $text")
                    }
                }
            } catch (_: IOException) {
            } finally {
                if (activeSockets.remove(address) != null) {
                    updateManagedDeviceState(address, ConnectionState.DISCONNECTED)
                    addLog(displayName, "Classic SPP disconnected")
                }
            }
        }
    }

    fun sendToDevice(address: String, message: String) {
        val device = _managedDevices.value[address] ?: return
        val bytes = message.toByteArray()
        when (device.type) {
            ConnectionType.CLASSIC -> {
                val socket = activeSockets[address] ?: return
                scope.launch {
                    try {
                        socket.outputStream.write(bytes)
                        socket.outputStream.flush()
                        addLog(device.name, "TX: $message")
                    } catch (e: IOException) {
                        addLog(device.name, "Send failed: ${e.message}", isError = true)
                    }
                }
            }
            ConnectionType.BLE -> {
                val gatt = activeGatts[address] ?: return
                val characteristic = activeWritableChars[address]
                if (characteristic == null) {
                    addLog(device.name, "No writable BLE characteristic found", isError = true)
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    gatt.writeCharacteristic(
                        characteristic,
                        bytes,
                        BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    )
                } else {
                    @Suppress("DEPRECATION")
                    characteristic.value = bytes
                    @Suppress("DEPRECATION")
                    gatt.writeCharacteristic(characteristic)
                }
                addLog(device.name, "TX: $message")
            }
        }
    }

    fun broadcastMessage(message: String) {
        val connected = _managedDevices.value.values.filter { it.state == ConnectionState.CONNECTED }
        if (connected.isEmpty()) {
            addLog("System", "No connected devices to send to", isError = true)
            return
        }
        connected.forEach { sendToDevice(it.address, message) }
    }

    fun disconnect(address: String) {
        val name = _managedDevices.value[address]?.name ?: address
        activeGatts.remove(address)?.let {
            it.disconnect()
            it.close()
        }
        activeWritableChars.remove(address)
        readerJobs.remove(address)?.cancel()
        activeSockets.remove(address)?.let {
            try {
                it.close()
            } catch (_: IOException) {
            }
        }
        _managedDevices.update { current -> current - address }
        addLog(name, "Disconnected")
    }

    fun disconnectAll() {
        val addresses = _managedDevices.value.keys.toList()
        addresses.forEach { disconnect(it) }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    private fun updateManagedDevice(device: ManagedDevice) {
        _managedDevices.update { current -> current + (device.address to device) }
    }

    private fun updateManagedDeviceState(
        address: String,
        state: ConnectionState,
        errorMessage: String? = null
    ) {
        _managedDevices.update { current ->
            val existing = current[address] ?: return@update current
            current + (address to existing.copy(state = state, errorMessage = errorMessage))
        }
    }

    private fun addLog(deviceName: String, message: String, isError: Boolean = false) {
        val entry = LogEntry(
            timestamp = timeFormat.format(Date()),
            deviceName = deviceName,
            message = message,
            isError = isError
        )
        _logs.update { current -> (listOf(entry) + current).take(50) }
    }

    fun release() {
        stopScan()
        disconnectAll()
        scope.cancel()
    }
}
