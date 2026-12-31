package com.example.multibt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
import java.util.concurrent.atomic.AtomicLong

/**
 * Manages Bluetooth device discovery, automatic tracking of OS-connected Bluetooth
 * profiles (A2DP, Headset/HFP, GATT, ACL), and concurrent app-level BLE GATT /
 * Classic SPP connections.
 */
@SuppressLint("MissingPermission")
class MultiBluetoothManager(private val context: Context) {

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private val A2DP_SINK_UUID: UUID = UUID.fromString("0000110B-0000-1000-8000-00805F9B34FB")
        private val HFP_UUID: UUID = UUID.fromString("0000111E-0000-1000-8000-00805F9B34FB")
        private val HSP_UUID: UUID = UUID.fromString("00001108-0000-1000-8000-00805F9B34FB")
        private val AUDIO_VIDEO_UUIDS = setOf(A2DP_SINK_UUID, HFP_UUID, HSP_UUID)

        private const val SCAN_TIMEOUT_MS = 20_000L
        private const val SCAN_THROTTLE_MS = 500L
        private const val MAX_UNBONDED_DEVICES = 80
        private const val MAX_DEVICE_NAME_LEN = 64
        private const val MAX_MESSAGE_LEN = 256
        private const val RX_UI_THROTTLE_MS = 100L
        private const val ACL_STALE_AUDIO_GRACE_MS = 10_000L
        private const val MAX_LOG_ENTRIES = 60
    }

    private val bluetoothManager: BluetoothManager? =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager?.adapter
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val nextAttemptId = AtomicLong(0L)

    // Active app-level concurrent sessions keyed by MAC address
    private val activeAttempts = ConcurrentHashMap<String, Long>()
    private val activeGatts = ConcurrentHashMap<String, BluetoothGatt>()
    private val activeWritableChars = ConcurrentHashMap<String, BluetoothGattCharacteristic>()
    private val pendingSockets = ConcurrentHashMap<String, BluetoothSocket>()
    private val activeSockets = ConcurrentHashMap<String, BluetoothSocket>()
    private val connectingJobs = ConcurrentHashMap<String, Job>()
    private val bleRetryJobs = ConcurrentHashMap<String, Job>()
    private val readerJobs = ConcurrentHashMap<String, Job>()
    private val bleRetriedAddresses = ConcurrentHashMap.newKeySet<String>()
    private val bleServicesCount = ConcurrentHashMap<String, Int>()
    private val appSessionState = ConcurrentHashMap<String, ConnectionState>()
    private val appSessionErrors = ConcurrentHashMap<String, String>()
    private val appSessionLastMessage = ConcurrentHashMap<String, String>()
    private val appSessionType = ConcurrentHashMap<String, ConnectionType>()

    // Throttling trackers
    private val lastScanUpdateMs = ConcurrentHashMap<String, Long>()
    private val lastRxUiUpdateMs = ConcurrentHashMap<String, Long>()
    private var scanTimeoutJob: Job? = null

    // OS-level connected state tracked via profile proxies + broadcasts
    @Volatile
    private var a2dpProxy: BluetoothA2dp? = null
    @Volatile
    private var headsetProxy: BluetoothHeadset? = null
    @Volatile
    private var a2dpProxyRequested = false
    @Volatile
    private var headsetProxyRequested = false
    private val aclConnectedAtMs = ConcurrentHashMap<String, Long>()
    private var receiverRegistered = false

    private val _isBluetoothEnabled = MutableStateFlow(safeIsBluetoothEnabled())
    val isBluetoothEnabled: StateFlow<Boolean> = _isBluetoothEnabled.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<Map<String, DiscoveredDevice>>(emptyMap())
    val discoveredDevices: StateFlow<Map<String, DiscoveredDevice>> = _discoveredDevices.asStateFlow()

    private val _managedDevices = MutableStateFlow<Map<String, ManagedDevice>>(emptyMap())
    val managedDevices: StateFlow<Map<String, ManagedDevice>> = _managedDevices.asStateFlow()

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    private val bleScanner: BluetoothLeScanner?
        get() = try {
            bluetoothAdapter?.bluetoothLeScanner
        } catch (_: SecurityException) {
            null
        }

    val isBluetoothSupported: Boolean
        get() = bluetoothAdapter != null

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            when (profile) {
                BluetoothProfile.A2DP -> a2dpProxy = proxy as? BluetoothA2dp
                BluetoothProfile.HEADSET -> headsetProxy = proxy as? BluetoothHeadset
            }
            syncSystemAndDevices()
        }

        override fun onServiceDisconnected(profile: Int) {
            when (profile) {
                BluetoothProfile.A2DP -> {
                    a2dpProxy = null
                    a2dpProxyRequested = false
                }
                BluetoothProfile.HEADSET -> {
                    headsetProxy = null
                    headsetProxyRequested = false
                }
            }
            syncSystemAndDevices()
        }
    }

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(
                        BluetoothAdapter.EXTRA_STATE,
                        BluetoothAdapter.ERROR
                    )
                    when (state) {
                        BluetoothAdapter.STATE_ON -> {
                            _isBluetoothEnabled.value = true
                            addLog("System", "Bluetooth turned on")
                            ensureProfileProxies()
                            syncSystemAndDevices()
                        }
                        BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> {
                            _isBluetoothEnabled.value = false
                            addLog("System", "Bluetooth turned off")
                            stopScan()
                            aclConnectedAtMs.clear()
                            clearAppSessions()
                            closeProfileProxies()
                            syncSystemAndDevices()
                        }
                    }
                }
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val device = intent.bluetoothDeviceExtra() ?: return
                    val address = safeAddress(device) ?: return
                    aclConnectedAtMs[address] = System.currentTimeMillis()
                    addLog(safeDeviceName(device), "Device connected to phone")
                    syncSystemAndDevices()
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = intent.bluetoothDeviceExtra() ?: return
                    val address = safeAddress(device) ?: return
                    aclConnectedAtMs.remove(address)
                    addLog(safeDeviceName(device), "Device disconnected from phone")
                    syncSystemAndDevices()
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val device = intent.bluetoothDeviceExtra() ?: return
                    val address = safeAddress(device) ?: return
                    val bondState = intent.getIntExtra(
                        BluetoothDevice.EXTRA_BOND_STATE,
                        BluetoothDevice.ERROR
                    )
                    if (bondState == BluetoothDevice.BOND_BONDED) {
                        addLog(safeDeviceName(device), "Device bonded in system settings")
                    } else if (bondState == BluetoothDevice.BOND_NONE) {
                        aclConnectedAtMs.remove(address)
                        addLog(safeDeviceName(device), "Device unbonded in system settings")
                    }
                    syncSystemAndDevices()
                }
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                    val device = intent.bluetoothDeviceExtra() ?: return
                    val state = intent.getIntExtra(
                        BluetoothProfile.EXTRA_STATE,
                        BluetoothProfile.STATE_DISCONNECTED
                    )
                    when (state) {
                        BluetoothProfile.STATE_CONNECTED ->
                            addLog(safeDeviceName(device), "Audio (A2DP) connected")
                        BluetoothProfile.STATE_DISCONNECTED ->
                            addLog(safeDeviceName(device), "Audio (A2DP) disconnected")
                    }
                    syncSystemAndDevices()
                }
                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                    val device = intent.bluetoothDeviceExtra() ?: return
                    val state = intent.getIntExtra(
                        BluetoothProfile.EXTRA_STATE,
                        BluetoothProfile.STATE_DISCONNECTED
                    )
                    when (state) {
                        BluetoothProfile.STATE_CONNECTED ->
                            addLog(safeDeviceName(device), "Call audio (HFP) connected")
                        BluetoothProfile.STATE_DISCONNECTED ->
                            addLog(safeDeviceName(device), "Call audio (HFP) disconnected")
                    }
                    syncSystemAndDevices()
                }
            }
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val address = safeAddress(device) ?: return
            val rawName = safeDeviceNameOrNull(device)
                ?: sanitizeBtText(result.scanRecord?.deviceName, MAX_DEVICE_NAME_LEN)
                ?: "Unknown BLE Device"
            val isBonded = safeIsBonded(device)
            val now = System.currentTimeMillis()
            val prevUpdate = lastScanUpdateMs[address] ?: 0L

            _discoveredDevices.update { current ->
                val existing = current[address]
                val nameImproved = existing != null &&
                    existing.name == "Unknown BLE Device" &&
                    rawName != "Unknown BLE Device"

                if (existing != null && !nameImproved && (now - prevUpdate) < SCAN_THROTTLE_MS) {
                    return@update current
                }
                lastScanUpdateMs[address] = now

                val finalName = if (rawName == "Unknown BLE Device" && existing != null &&
                    existing.name != "Unknown BLE Device"
                ) {
                    existing.name
                } else {
                    rawName
                }

                val entry = DiscoveredDevice(
                    address = address,
                    name = finalName,
                    type = existing?.type ?: ConnectionType.BLE,
                    rssi = result.rssi,
                    isBonded = isBonded || (existing?.isBonded == true),
                    isAudioDevice = existing?.isAudioDevice ?: safeIsAudioDevice(device),
                    supportsSpp = existing?.supportsSpp ?: safeSupportsSpp(device),
                    isSystemConnected = existing?.isSystemConnected ?: false,
                    activeProfiles = existing?.activeProfiles ?: emptySet()
                )

                val next = current.toMutableMap()
                if (existing == null && !entry.isBonded) {
                    enforceUnbondedCap(next)
                }
                next[address] = entry
                next
            }
        }

        override fun onScanFailed(errorCode: Int) {
            scanTimeoutJob?.cancel()
            scanTimeoutJob = null
            _isScanning.value = false
            val reason = when (errorCode) {
                SCAN_FAILED_ALREADY_STARTED -> "scan already started"
                SCAN_FAILED_APPLICATION_REGISTRATION_FAILED -> "app registration failed"
                SCAN_FAILED_INTERNAL_ERROR -> "internal Bluetooth error"
                SCAN_FAILED_FEATURE_UNSUPPORTED -> "BLE scanning unsupported"
                else -> "error code $errorCode"
            }
            addLog("Scanner", "BLE scan failed ($reason)", isError = true)
        }
    }

    init {
        registerBluetoothReceiver()
    }

    private fun enforceUnbondedCap(map: MutableMap<String, DiscoveredDevice>) {
        val managed = _managedDevices.value
        val evictable = map.values.filter { !it.isBonded && !it.isSystemConnected && it.address !in managed }
        if (evictable.size < MAX_UNBONDED_DEVICES) return
        val victim = evictable.minByOrNull { it.rssi ?: Int.MIN_VALUE } ?: return
        map.remove(victim.address)
        lastScanUpdateMs.remove(victim.address)
    }

    private fun registerBluetoothReceiver() {
        if (receiverRegistered || bluetoothAdapter == null) return
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(
            context,
            bluetoothReceiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED
        )
        receiverRegistered = true
    }

    private fun ensureProfileProxies() {
        val adapter = bluetoothAdapter ?: return
        if (!safeIsBluetoothEnabled()) return
        try {
            if (!a2dpProxyRequested) {
                a2dpProxyRequested = adapter.getProfileProxy(context, profileListener, BluetoothProfile.A2DP)
            }
            if (!headsetProxyRequested) {
                headsetProxyRequested = adapter.getProfileProxy(context, profileListener, BluetoothProfile.HEADSET)
            }
        } catch (_: SecurityException) {
            addLog("System", "Missing BLUETOOTH_CONNECT permission for audio status", isError = true)
        }
    }

    private fun closeProfileProxies() {
        val adapter = bluetoothAdapter
        if (adapter != null) {
            a2dpProxy?.let {
                try {
                    adapter.closeProfileProxy(BluetoothProfile.A2DP, it)
                } catch (_: Exception) {
                }
            }
            headsetProxy?.let {
                try {
                    adapter.closeProfileProxy(BluetoothProfile.HEADSET, it)
                } catch (_: Exception) {
                }
            }
        }
        a2dpProxy = null
        headsetProxy = null
        a2dpProxyRequested = false
        headsetProxyRequested = false
    }

    fun refreshState() {
        val enabled = safeIsBluetoothEnabled()
        _isBluetoothEnabled.value = enabled
        if (!enabled) {
            syncSystemAndDevices()
            return
        }
        ensureProfileProxies()
        syncSystemAndDevices()
    }

    fun loadBondedDevices() {
        refreshState()
        val bondedCount = _discoveredDevices.value.values.count { it.isBonded }
        val connectedCount = _managedDevices.value.values.count { it.state == ConnectionState.CONNECTED }
        addLog("System", "Refreshed: $connectedCount connected, $bondedCount saved")
    }

    private fun syncSystemAndDevices() {
        val adapter = bluetoothAdapter ?: return
        val enabled = safeIsBluetoothEnabled()
        _isBluetoothEnabled.value = enabled
        if (!enabled) {
            _managedDevices.value = emptyMap()
            return
        }

        val bondedDevices = try {
            adapter.bondedDevices.orEmpty()
        } catch (_: SecurityException) {
            addLog("System", "Missing BLUETOOTH_CONNECT permission", isError = true)
            return
        }

        // Gather live OS-connected devices across A2DP, HFP (Headset), and GATT
        val profilesByAddress = mutableMapOf<String, MutableSet<String>>()
        val systemDevicesByAddress = mutableMapOf<String, BluetoothDevice>()

        fun recordProfile(device: BluetoothDevice, label: String) {
            val address = safeAddress(device) ?: return
            systemDevicesByAddress[address] = device
            profilesByAddress.getOrPut(address) { linkedSetOf() }.add(label)
        }

        try {
            a2dpProxy?.connectedDevices.orEmpty().forEach { recordProfile(it, "A2DP") }
        } catch (_: Exception) {
        }

        try {
            headsetProxy?.connectedDevices.orEmpty().forEach { recordProfile(it, "HFP") }
        } catch (_: Exception) {
        }

        try {
            bluetoothManager?.getConnectedDevices(BluetoothProfile.GATT).orEmpty().forEach {
                recordProfile(it, "BLE")
            }
        } catch (_: Exception) {
        }

        // Include recent ACL-connected devices while expiring stale audio ghosts
        val now = System.currentTimeMillis()
        val proxiesReady = a2dpProxy != null && headsetProxy != null
        for ((address, connectedAt) in aclConnectedAtMs.entries.toList()) {
            if (address in profilesByAddress) continue
            val device = try {
                adapter.getRemoteDevice(address)
            } catch (_: IllegalArgumentException) {
                aclConnectedAtMs.remove(address)
                null
            } ?: continue
            val isStaleAudio = proxiesReady &&
                safeIsAudioDevice(device) &&
                (now - connectedAt) > ACL_STALE_AUDIO_GRACE_MS
            if (isStaleAudio) {
                aclConnectedAtMs.remove(address)
                continue
            }
            recordProfile(device, "Connected")
        }

        // Rebuild discovered devices preserving live BLE scan results
        val bondedByAddress = bondedDevices.mapNotNull { dev ->
            safeAddress(dev)?.let { it to dev }
        }.toMap()

        _discoveredDevices.update { current ->
            val updated = current.toMutableMap()

            for ((address, existing) in current) {
                val btDevice = bondedByAddress[address] ?: systemDevicesByAddress[address]
                val profiles = profilesByAddress[address].orEmpty()
                val isSysConn = profiles.isNotEmpty()
                val isBonded = address in bondedByAddress
                if (btDevice != null) {
                    val isAudio = safeIsAudioDevice(btDevice)
                    val supportsSpp = safeSupportsSpp(btDevice)
                    val name = safeDeviceNameOrNull(btDevice) ?: existing.name
                    val type = resolveConnectionType(btDevice, isAudio, supportsSpp, existing.type)
                    updated[address] = existing.copy(
                        name = name,
                        type = type,
                        isBonded = isBonded,
                        isAudioDevice = isAudio,
                        supportsSpp = supportsSpp,
                        isSystemConnected = isSysConn,
                        activeProfiles = profiles
                    )
                } else {
                    updated[address] = existing.copy(
                        isBonded = false,
                        isSystemConnected = isSysConn,
                        activeProfiles = profiles
                    )
                }
            }

            val allKnown = LinkedHashMap<String, BluetoothDevice>()
            bondedByAddress.forEach { (addr, dev) -> allKnown[addr] = dev }
            systemDevicesByAddress.forEach { (addr, dev) -> allKnown.putIfAbsent(addr, dev) }

            for ((address, device) in allKnown) {
                if (address in updated) continue
                val profiles = profilesByAddress[address].orEmpty()
                val isAudio = safeIsAudioDevice(device)
                val supportsSpp = safeSupportsSpp(device)
                val fallbackType = if (profiles == setOf("BLE")) ConnectionType.BLE else ConnectionType.CLASSIC
                val type = resolveConnectionType(device, isAudio, supportsSpp, fallbackType)
                updated[address] = DiscoveredDevice(
                    address = address,
                    name = safeDeviceName(device),
                    type = type,
                    rssi = null,
                    isBonded = address in bondedByAddress,
                    isAudioDevice = isAudio,
                    supportsSpp = supportsSpp,
                    isSystemConnected = profiles.isNotEmpty(),
                    activeProfiles = profiles
                )
            }
            updated
        }

        // Rebuild managed devices from union of OS-connected and app-tracked sessions
        val discoveredSnapshot = _discoveredDevices.value
        val managedAddresses = LinkedHashSet<String>().apply {
            addAll(profilesByAddress.keys)
            addAll(appSessionState.keys)
            addAll(activeGatts.keys)
            addAll(activeSockets.keys)
        }

        val updatedManaged = LinkedHashMap<String, ManagedDevice>()
        for (address in managedAddresses) {
            val disc = discoveredSnapshot[address]
            val profiles = profilesByAddress[address].orEmpty().toMutableSet()
            val isSysConn = profiles.isNotEmpty()
            val socketConnected = activeSockets[address]?.isConnected == true
            val appState = appSessionState[address]
            val hasWritableBle = activeWritableChars.containsKey(address)
            val hasAppConnected = socketConnected || (appState == ConnectionState.CONNECTED && activeGatts.containsKey(address))

            if (socketConnected) profiles.add("SPP")
            if (activeGatts.containsKey(address) && appState == ConnectionState.CONNECTED) {
                profiles.add("BLE")
            }

            val finalState = when {
                isSysConn || hasAppConnected -> ConnectionState.CONNECTED
                appState == ConnectionState.CONNECTING -> ConnectionState.CONNECTING
                appState == ConnectionState.ERROR -> ConnectionState.ERROR
                else -> ConnectionState.DISCONNECTED
            }

            if (finalState == ConnectionState.DISCONNECTED && !isSysConn && appState == null) {
                continue
            }

            val name = disc?.name ?: safeNameFromAddress(address)
            val isAudio = disc?.isAudioDevice ?: false
            val supportsSpp = disc?.supportsSpp ?: false
            val type = when {
                socketConnected -> ConnectionType.CLASSIC
                appSessionType[address] != null && !isSysConn -> appSessionType[address]!!
                isAudio && isSysConn -> ConnectionType.AUDIO
                disc != null -> disc.type
                profiles.contains("BLE") -> ConnectionType.BLE
                else -> ConnectionType.CLASSIC
            }

            updatedManaged[address] = ManagedDevice(
                address = address,
                name = name,
                type = type,
                state = finalState,
                rssi = disc?.rssi,
                servicesCount = bleServicesCount[address] ?: 0,
                lastMessage = appSessionLastMessage[address],
                errorMessage = if (finalState == ConnectionState.ERROR) appSessionErrors[address] else null,
                isSystemConnected = isSysConn,
                hasAppSession = hasAppConnected || appState == ConnectionState.CONNECTING,
                activeProfiles = profiles,
                canSendData = socketConnected || (hasAppConnected && hasWritableBle),
                isAudioDevice = isAudio,
                supportsSpp = supportsSpp
            )
        }
        _managedDevices.value = updatedManaged
    }

    fun startScan() {
        val scanner = bleScanner
        if (scanner == null || !_isBluetoothEnabled.value) {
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
            addLog("Scanner", "Started BLE scan (auto-stops in 20s)")
            scanTimeoutJob?.cancel()
            scanTimeoutJob = scope.launch {
                delay(SCAN_TIMEOUT_MS)
                if (_isScanning.value) {
                    stopScan()
                    addLog("Scanner", "BLE scan stopped automatically after 20s")
                }
            }
        } catch (_: SecurityException) {
            addLog("Scanner", "Permission denied for BLE scan", isError = true)
        }
    }

    fun stopScan() {
        scanTimeoutJob?.cancel()
        scanTimeoutJob = null
        if (!_isScanning.value) return
        try {
            bleScanner?.stopScan(scanCallback)
        } catch (_: Exception) {
        }
        _isScanning.value = false
        addLog("Scanner", "Stopped BLE scan")
    }

    fun connect(deviceInfo: DiscoveredDevice, forceSpp: Boolean = false) {
        val adapter = bluetoothAdapter ?: return
        if (!_isBluetoothEnabled.value) {
            addLog(deviceInfo.name, "Turn on Bluetooth first", isError = true)
            return
        }

        // Always stop BLE scan before connecting to reduce GATT 133 errors
        stopScan()

        val btDevice = try {
            adapter.getRemoteDevice(deviceInfo.address)
        } catch (_: IllegalArgumentException) {
            addLog(deviceInfo.name, "Invalid device address", isError = true)
            return
        }

        val address = deviceInfo.address
        cancelPendingWork(address)

        val attemptId = nextAttemptId.incrementAndGet()
        activeAttempts[address] = attemptId
        appSessionErrors.remove(address)
        appSessionState[address] = ConnectionState.CONNECTING

        val useBle = !forceSpp && deviceInfo.type == ConnectionType.BLE
        appSessionType[address] = if (useBle) ConnectionType.BLE else ConnectionType.CLASSIC

        if (useBle) {
            bleRetriedAddresses.remove(address)
            addLog(deviceInfo.name, "Connecting via BLE...")
            syncSystemAndDevices()
            connectBle(btDevice, deviceInfo.name, attemptId, isRetry = false)
        } else {
            if (!forceSpp && deviceInfo.isAudioDevice && !deviceInfo.supportsSpp) {
                activeAttempts.remove(address)
                appSessionState[address] = ConnectionState.ERROR
                appSessionErrors[address] =
                    "Audio device (${deviceInfo.name}) does not advertise Classic SPP. Connect it in Bluetooth Settings, or tap Try SPP."
                addLog(
                    deviceInfo.name,
                    "Skipped automatic SPP: audio device should use Bluetooth Settings.",
                    isError = true
                )
                syncSystemAndDevices()
                return
            }
            addLog(deviceInfo.name, "Connecting via Classic SPP...")
            syncSystemAndDevices()
            connectClassic(btDevice, deviceInfo.name, attemptId)
        }
    }

    fun retry(address: String) {
        val disc = _discoveredDevices.value[address]
        if (disc != null) {
            val forceSpp = disc.isAudioDevice
            connect(disc, forceSpp = forceSpp)
            return
        }
        val managed = _managedDevices.value[address] ?: return
        connect(
            DiscoveredDevice(
                address = managed.address,
                name = managed.name,
                type = if (managed.type == ConnectionType.AUDIO) ConnectionType.CLASSIC else managed.type,
                rssi = managed.rssi,
                isAudioDevice = managed.isAudioDevice,
                supportsSpp = managed.supportsSpp
            ),
            forceSpp = managed.isAudioDevice
        )
    }

    private fun cancelPendingWork(address: String) {
        bleRetryJobs.remove(address)?.cancel()
        connectingJobs.remove(address)?.cancel()
        pendingSockets.remove(address)?.let {
            try {
                it.close()
            } catch (_: IOException) {
            }
        }
        activeGatts.remove(address)?.let { safeCloseGatt(it) }
        activeWritableChars.remove(address)
        bleServicesCount.remove(address)
        readerJobs.remove(address)?.cancel()
        activeSockets.remove(address)?.let {
            try {
                it.close()
            } catch (_: IOException) {
            }
        }
    }

    private fun isCurrentAttempt(address: String, attemptId: Long): Boolean {
        return activeAttempts[address] == attemptId
    }

    private fun connectBle(
        device: BluetoothDevice,
        displayName: String,
        attemptId: Long,
        isRetry: Boolean
    ) {
        val address = safeAddress(device) ?: return
        if (!isCurrentAttempt(address, attemptId)) return

        activeGatts.remove(address)?.let { safeCloseGatt(it) }
        activeWritableChars.remove(address)
        bleServicesCount.remove(address)

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                val devAddress = safeAddress(gatt.device) ?: address
                if (!isCurrentAttempt(devAddress, attemptId) ||
                    (activeGatts[devAddress] != null && activeGatts[devAddress] !== gatt)
                ) {
                    safeCloseGatt(gatt)
                    return
                }

                if (status != BluetoothGatt.GATT_SUCCESS && newState != BluetoothProfile.STATE_CONNECTED) {
                    activeGatts.remove(devAddress, gatt)
                    activeWritableChars.remove(devAddress)
                    bleServicesCount.remove(devAddress)
                    safeCloseGatt(gatt)

                    if (status == 133 && !isRetry && bleRetriedAddresses.add(devAddress)) {
                        addLog(displayName, "GATT 133 encountered — retrying once...")
                        bleRetryJobs.remove(devAddress)?.cancel()
                        bleRetryJobs[devAddress] = scope.launch {
                            delay(400)
                            if (isCurrentAttempt(devAddress, attemptId)) {
                                connectBle(device, displayName, attemptId, isRetry = true)
                            }
                        }
                        return
                    }

                    val message = formatGattError(status)
                    activeAttempts.remove(devAddress, attemptId)
                    appSessionState[devAddress] = ConnectionState.ERROR
                    appSessionErrors[devAddress] = message
                    addLog(displayName, message, isError = true)
                    syncSystemAndDevices()
                    return
                }

                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        activeGatts[devAddress] = gatt
                        appSessionState[devAddress] = ConnectionState.CONNECTED
                        appSessionErrors.remove(devAddress)
                        addLog(displayName, "BLE connected")
                        syncSystemAndDevices()
                        try {
                            gatt.discoverServices()
                        } catch (_: SecurityException) {
                            addLog(displayName, "Missing BLUETOOTH_CONNECT for service discovery", isError = true)
                        }
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        activeGatts.remove(devAddress, gatt)
                        activeWritableChars.remove(devAddress)
                        bleServicesCount.remove(devAddress)
                        safeCloseGatt(gatt)
                        activeAttempts.remove(devAddress, attemptId)
                        appSessionState.remove(devAddress)
                        addLog(displayName, "BLE disconnected")
                        syncSystemAndDevices()
                    }
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                val devAddress = safeAddress(gatt.device) ?: address
                if (!isCurrentAttempt(devAddress, attemptId) || activeGatts[devAddress] !== gatt) return
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    val services = gatt.services.orEmpty()
                    val writable = services.flatMap { it.characteristics.orEmpty() }.firstOrNull { char ->
                        (char.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0 ||
                            (char.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                    }
                    if (writable != null) {
                        activeWritableChars[devAddress] = writable
                    }
                    bleServicesCount[devAddress] = services.size
                    addLog(
                        displayName,
                        "Discovered ${services.size} GATT service(s)" +
                            if (writable != null) " (writable)" else " (read-only)"
                    )
                    syncSystemAndDevices()
                }
            }

            override fun onCharacteristicWrite(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                val devAddress = safeAddress(gatt.device) ?: address
                if (!isCurrentAttempt(devAddress, attemptId)) return
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    addLog(displayName, "BLE write rejected (GATT $status)", isError = true)
                }
            }

            @Deprecated("Deprecated in API 33")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic
            ) {
                val devAddress = safeAddress(gatt.device) ?: address
                if (!isCurrentAttempt(devAddress, attemptId) || activeGatts[devAddress] !== gatt) return
                @Suppress("DEPRECATION")
                val text = sanitizeBtText(characteristic.value?.decodeToString(), MAX_MESSAGE_LEN) ?: return
                recordIncomingMessage(devAddress, displayName, text)
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                val devAddress = safeAddress(gatt.device) ?: address
                if (!isCurrentAttempt(devAddress, attemptId) || activeGatts[devAddress] !== gatt) return
                val text = sanitizeBtText(value.decodeToString(), MAX_MESSAGE_LEN) ?: return
                recordIncomingMessage(devAddress, displayName, text)
            }
        }

        val gatt = try {
            device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        } catch (_: SecurityException) {
            activeAttempts.remove(address, attemptId)
            appSessionState[address] = ConnectionState.ERROR
            appSessionErrors[address] = "Missing Bluetooth permission"
            addLog(displayName, "Permission denied for BLE connect", isError = true)
            syncSystemAndDevices()
            return
        }

        if (gatt != null) {
            if (isCurrentAttempt(address, attemptId)) {
                activeGatts[address] = gatt
            } else {
                safeCloseGatt(gatt)
            }
        } else {
            activeAttempts.remove(address, attemptId)
            appSessionState[address] = ConnectionState.ERROR
            appSessionErrors[address] = "Could not start BLE connection"
            addLog(displayName, "connectGatt returned null", isError = true)
            syncSystemAndDevices()
        }
    }

    private fun connectClassic(device: BluetoothDevice, displayName: String, attemptId: Long) {
        val address = safeAddress(device) ?: return
        connectingJobs[address] = scope.launch {
            var socket: BluetoothSocket? = null
            try {
                socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                if (!isCurrentAttempt(address, attemptId)) {
                    socket.close()
                    return@launch
                }
                pendingSockets[address] = socket
                socket.connect()
                pendingSockets.remove(address, socket)

                if (!isCurrentAttempt(address, attemptId)) {
                    socket.close()
                    return@launch
                }

                activeSockets[address] = socket
                appSessionState[address] = ConnectionState.CONNECTED
                appSessionErrors.remove(address)
                addLog(displayName, "Classic SPP connected")
                syncSystemAndDevices()
                startClassicReader(address, displayName, socket, attemptId)
            } catch (e: IOException) {
                pendingSockets.remove(address)
                socket?.let {
                    try {
                        it.close()
                    } catch (_: IOException) {
                    }
                }
                if (!isCurrentAttempt(address, attemptId)) return@launch
                val message = formatSppError(e.message)
                activeAttempts.remove(address, attemptId)
                appSessionState[address] = ConnectionState.ERROR
                appSessionErrors[address] = message
                addLog(displayName, "SPP connect failed: $message", isError = true)
                syncSystemAndDevices()
            } catch (_: SecurityException) {
                pendingSockets.remove(address)
                if (!isCurrentAttempt(address, attemptId)) return@launch
                activeAttempts.remove(address, attemptId)
                appSessionState[address] = ConnectionState.ERROR
                appSessionErrors[address] = "Missing Bluetooth permission"
                addLog(displayName, "Permission denied for SPP", isError = true)
                syncSystemAndDevices()
            } finally {
                connectingJobs.remove(address)
            }
        }
    }

    private fun startClassicReader(
        address: String,
        displayName: String,
        socket: BluetoothSocket,
        attemptId: Long
    ) {
        readerJobs[address]?.cancel()
        readerJobs[address] = scope.launch {
            val buffer = ByteArray(1024)
            try {
                val input = socket.inputStream
                while (socket.isConnected && isCurrentAttempt(address, attemptId)) {
                    val bytes = input.read(buffer)
                    if (bytes <= 0) break
                    val text = sanitizeBtText(buffer.copyOf(bytes).decodeToString(), MAX_MESSAGE_LEN)
                    if (text != null) {
                        recordIncomingMessage(address, displayName, text)
                    }
                }
            } catch (_: IOException) {
            } finally {
                if (activeSockets.remove(address, socket)) {
                    if (isCurrentAttempt(address, attemptId)) {
                        activeAttempts.remove(address, attemptId)
                        appSessionState.remove(address)
                    }
                    addLog(displayName, "Classic SPP disconnected")
                    syncSystemAndDevices()
                }
            }
        }
    }

    private fun recordIncomingMessage(address: String, displayName: String, text: String) {
        appSessionLastMessage[address] = text
        val now = System.currentTimeMillis()
        val prev = lastRxUiUpdateMs[address] ?: 0L
        if (now - prev >= RX_UI_THROTTLE_MS) {
            lastRxUiUpdateMs[address] = now
            _managedDevices.update { current ->
                val existing = current[address] ?: return@update current
                current + (address to existing.copy(lastMessage = text))
            }
            addLog(displayName, "RX: $text")
        }
    }

    fun sendToDevice(address: String, message: String) {
        val device = _managedDevices.value[address] ?: return
        val bytes = message.toByteArray()
        val socket = activeSockets[address]
        if (socket != null && socket.isConnected) {
            scope.launch {
                try {
                    socket.outputStream.write(bytes)
                    socket.outputStream.flush()
                    addLog(device.name, "TX: $message")
                } catch (e: IOException) {
                    addLog(device.name, "Send failed: ${e.message}", isError = true)
                }
            }
            return
        }

        val gatt = activeGatts[address]
        val characteristic = activeWritableChars[address]
        if (gatt != null && characteristic != null) {
            val writeType =
                if ((characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) {
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                } else {
                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val result = gatt.writeCharacteristic(characteristic, bytes, writeType)
                    if (result == BluetoothStatusCodes.SUCCESS) {
                        addLog(device.name, "TX: $message")
                    } else {
                        addLog(device.name, "BLE write failed (code $result)", isError = true)
                    }
                } else {
                    @Suppress("DEPRECATION")
                    characteristic.value = bytes
                    @Suppress("DEPRECATION")
                    val queued = gatt.writeCharacteristic(characteristic)
                    if (queued) {
                        addLog(device.name, "TX: $message")
                    } else {
                        addLog(device.name, "BLE write failed to queue", isError = true)
                    }
                }
            } catch (_: SecurityException) {
                addLog(device.name, "Missing BLUETOOTH_CONNECT permission to send", isError = true)
            }
            return
        }

        addLog(device.name, "No writable SPP/BLE channel on this device", isError = true)
    }

    fun sendToTargets(targetAddresses: Set<String>, message: String) {
        val targets = _managedDevices.value.values.filter {
            it.canSendData && it.address in targetAddresses
        }
        if (targets.isEmpty()) {
            addLog("System", "Select at least one writable device before sending", isError = true)
            return
        }
        targets.forEach { sendToDevice(it.address, message) }
    }

    fun disconnect(address: String) {
        val name = _managedDevices.value[address]?.name
            ?: _discoveredDevices.value[address]?.name
            ?: address
        val hadAppSession = activeAttempts.remove(address) != null ||
            activeGatts.containsKey(address) ||
            activeSockets.containsKey(address) ||
            pendingSockets.containsKey(address) ||
            appSessionState.containsKey(address)

        cancelPendingWork(address)
        appSessionState.remove(address)
        appSessionErrors.remove(address)
        appSessionType.remove(address)
        lastRxUiUpdateMs.remove(address)

        if (hadAppSession) {
            addLog(name, "Closed app connection")
        }
        syncSystemAndDevices()
    }

    fun dismissIssue(address: String) {
        activeAttempts.remove(address)
        bleRetryJobs.remove(address)?.cancel()
        appSessionState.remove(address)
        appSessionErrors.remove(address)
        appSessionType.remove(address)
        syncSystemAndDevices()
    }

    fun disconnectAllAppSessions() {
        val addresses = (
            activeAttempts.keys +
                activeGatts.keys +
                activeSockets.keys +
                pendingSockets.keys +
                appSessionState.keys
            ).toSet()
        addresses.forEach { disconnect(it) }
    }

    private fun clearAppSessions() {
        activeAttempts.clear()
        bleRetryJobs.values.forEach { it.cancel() }
        bleRetryJobs.clear()
        connectingJobs.values.forEach { it.cancel() }
        connectingJobs.clear()
        pendingSockets.values.forEach {
            try {
                it.close()
            } catch (_: IOException) {
            }
        }
        pendingSockets.clear()
        activeGatts.values.forEach { safeCloseGatt(it) }
        activeGatts.clear()
        activeWritableChars.clear()
        bleServicesCount.clear()
        readerJobs.values.forEach { it.cancel() }
        readerJobs.clear()
        activeSockets.values.forEach {
            try {
                it.close()
            } catch (_: IOException) {
            }
        }
        activeSockets.clear()
        appSessionState.clear()
        appSessionErrors.clear()
        appSessionType.clear()
        lastRxUiUpdateMs.clear()
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    private fun resolveConnectionType(
        device: BluetoothDevice,
        isAudio: Boolean,
        supportsSpp: Boolean,
        fallback: ConnectionType
    ): ConnectionType {
        return when {
            isAudio -> ConnectionType.AUDIO
            supportsSpp -> ConnectionType.CLASSIC
            else -> when (safeDeviceType(device)) {
                BluetoothDevice.DEVICE_TYPE_LE -> ConnectionType.BLE
                BluetoothDevice.DEVICE_TYPE_CLASSIC -> ConnectionType.CLASSIC
                else -> fallback
            }
        }
    }

    private fun formatGattError(status: Int): String {
        return when (status) {
            133 -> "BLE failed (GATT 133). Device may be busy, out of range, or doesn't accept BLE connections."
            8 -> "BLE timed out (GATT 8). Move the device closer and try again."
            19 -> "Device closed the BLE connection (GATT 19)."
            22 -> "Phone Bluetooth stack ended the connection (GATT 22)."
            62 -> "Failed to establish BLE link (GATT 62). Try again."
            else -> "BLE error (GATT status $status)."
        }
    }

    private fun formatSppError(raw: String?): String {
        val msg = sanitizeBtText(raw, 160).orEmpty()
        return if (msg.contains("read failed", ignoreCase = true) ||
            msg.contains("closed or timeout", ignoreCase = true)
        ) {
            "Device rejected Classic SPP serial connection (common on audio earbuds). Connect it in Bluetooth Settings instead."
        } else {
            msg.ifBlank { "Classic SPP connection failed" }
        }
    }

    private fun safeCloseGatt(gatt: BluetoothGatt) {
        try {
            gatt.disconnect()
        } catch (_: Exception) {
        }
        try {
            gatt.close()
        } catch (_: Exception) {
        }
    }

    private fun safeIsBluetoothEnabled(): Boolean {
        return try {
            bluetoothAdapter?.isEnabled == true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun safeAddress(device: BluetoothDevice): String? {
        return try {
            device.address
        } catch (_: SecurityException) {
            null
        }
    }

    private fun safeDeviceName(device: BluetoothDevice): String {
        return safeDeviceNameOrNull(device) ?: safeAddress(device) ?: "Unknown Device"
    }

    private fun safeDeviceNameOrNull(device: BluetoothDevice): String? {
        return try {
            sanitizeBtText(device.name, MAX_DEVICE_NAME_LEN)
        } catch (_: SecurityException) {
            null
        }
    }

    private fun safeNameFromAddress(address: String): String {
        val adapter = bluetoothAdapter ?: return address
        return try {
            safeDeviceName(adapter.getRemoteDevice(address))
        } catch (_: Exception) {
            address
        }
    }

    private fun safeIsBonded(device: BluetoothDevice): Boolean {
        return try {
            device.bondState == BluetoothDevice.BOND_BONDED
        } catch (_: SecurityException) {
            false
        }
    }

    private fun safeDeviceType(device: BluetoothDevice): Int {
        return try {
            device.type
        } catch (_: SecurityException) {
            BluetoothDevice.DEVICE_TYPE_UNKNOWN
        }
    }

    private fun safeIsAudioDevice(device: BluetoothDevice): Boolean {
        return try {
            val major = device.bluetoothClass?.majorDeviceClass
            if (major == BluetoothClass.Device.Major.AUDIO_VIDEO) return true
            val uuids: Array<ParcelUuid>? = device.uuids
            uuids?.any { it.uuid in AUDIO_VIDEO_UUIDS } == true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun safeSupportsSpp(device: BluetoothDevice): Boolean {
        return try {
            device.uuids?.any { it.uuid == SPP_UUID } == true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun addLog(deviceName: String, message: String, isError: Boolean = false) {
        val ts = synchronized(timeFormat) { timeFormat.format(Date()) }
        val entry = LogEntry(
            timestamp = ts,
            deviceName = sanitizeBtText(deviceName, MAX_DEVICE_NAME_LEN) ?: "System",
            message = sanitizeBtText(message, MAX_MESSAGE_LEN) ?: "",
            isError = isError
        )
        _logs.update { current -> (listOf(entry) + current).take(MAX_LOG_ENTRIES) }
    }

    fun release() {
        stopScan()
        clearAppSessions()
        if (receiverRegistered) {
            try {
                context.unregisterReceiver(bluetoothReceiver)
            } catch (_: IllegalArgumentException) {
            }
            receiverRegistered = false
        }
        closeProfileProxies()
        scope.cancel()
    }
}

private fun sanitizeBtText(raw: String?, maxLen: Int): String? {
    if (raw == null) return null
    val sb = StringBuilder(minOf(raw.length, maxLen))
    var prevSpace = true
    for (ch in raw) {
        if (sb.length >= maxLen) break
        // Strip ISO control characters and Unicode bidi override/isolate marks
        if (ch == '\u200E' || ch == '\u200F' || ch == '\u061C' ||
            ch in '\u202A'..'\u202E' || ch in '\u2066'..'\u2069'
        ) {
            continue
        }
        if (ch.isISOControl() || ch.isWhitespace()) {
            if (!prevSpace) {
                sb.append(' ')
                prevSpace = true
            }
        } else {
            sb.append(ch)
            prevSpace = false
        }
    }
    return sb.toString().trim().takeIf { it.isNotEmpty() }
}

private fun Intent.bluetoothDeviceExtra(): BluetoothDevice? {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
    } else {
        @Suppress("DEPRECATION")
        getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
    }
}
