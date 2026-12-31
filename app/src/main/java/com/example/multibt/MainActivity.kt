package com.example.multibt

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.BluetoothSearching
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.multibt.ui.theme.MultiBTConnectTheme

class MultiBluetoothViewModel(application: Application) : AndroidViewModel(application) {
    val btManager = MultiBluetoothManager(application.applicationContext)

    override fun onCleared() {
        super.onCleared()
        btManager.release()
    }
}

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val viewModel = ViewModelProvider(this)[MultiBluetoothViewModel::class.java]

        setContent {
            MultiBTConnectTheme {
                MultiBluetoothApp(btManager = viewModel.btManager)
            }
        }
    }
}

private fun requiredBluetoothPermissions(): Array<String> {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT
        )
    } else {
        arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
    }
}

private fun hasBluetoothPermissions(context: android.content.Context): Boolean {
    return requiredBluetoothPermissions().all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }
}

private fun openBluetoothSettings(context: android.content.Context) {
    val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MultiBluetoothApp(btManager: MultiBluetoothManager) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var permissionsGranted by remember {
        mutableStateOf(hasBluetoothPermissions(context))
    }

    val isBluetoothEnabled by btManager.isBluetoothEnabled.collectAsState()
    val isScanning by btManager.isScanning.collectAsState()
    val discoveredMap by btManager.discoveredDevices.collectAsState()
    val managedMap by btManager.managedDevices.collectAsState()
    val logs by btManager.logs.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var messageText by remember { mutableStateOf("") }
    var selectedTargets by remember { mutableStateOf<Set<String>>(emptySet()) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        permissionsGranted = results.values.all { it }
        if (permissionsGranted) {
            btManager.loadBondedDevices()
        }
    }

    val enableBtLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (hasBluetoothPermissions(context)) {
            btManager.refreshState()
        }
    }

    // Re-check permissions and re-sync OS Bluetooth connections whenever returning from Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val granted = hasBluetoothPermissions(context)
                permissionsGranted = granted
                if (granted) {
                    btManager.refreshState()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(permissionsGranted, isBluetoothEnabled) {
        if (permissionsGranted) {
            btManager.loadBondedDevices()
        }
    }

    val managedList = remember(managedMap) { managedMap.values.toList() }
    val connectedDevices = remember(managedList) {
        managedList.filter { it.state == ConnectionState.CONNECTED }
    }
    val connectingDevices = remember(managedList) {
        managedList.filter { it.state == ConnectionState.CONNECTING }
    }
    val errorDevices = remember(managedList) {
        managedList.filter { it.state == ConnectionState.ERROR }
    }
    val writableDevices = remember(connectedDevices) {
        connectedDevices.filter { it.canSendData }
    }

    // Keep send target selection valid; auto-select only when a single writable device is connected
    val effectiveTargets = remember(writableDevices, selectedTargets) {
        val writableAddresses = writableDevices.map { it.address }.toSet()
        val pruned = selectedTargets.intersect(writableAddresses)
        if (writableAddresses.size == 1) writableAddresses else pruned
    }

    val connectedCount = connectedDevices.size
    val hasAppSessions = managedList.any { it.hasAppSession }

    val discoveredList = remember(discoveredMap, managedMap) {
        discoveredMap.values.sortedWith(
            compareByDescending<DiscoveredDevice> {
                it.isSystemConnected || managedMap[it.address]?.state == ConnectionState.CONNECTED
            }
                .thenByDescending { managedMap[it.address]?.state == ConnectionState.CONNECTING }
                .thenByDescending { managedMap[it.address]?.state == ConnectionState.ERROR }
                .thenByDescending { it.isBonded }
                .thenByDescending { it.rssi ?: Int.MIN_VALUE }
                .thenBy { it.name.lowercase() }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.primary),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.BluetoothConnected,
                                contentDescription = "MultiBT Connect logo",
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "MultiBT Connect",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = when {
                                    connectedCount == 1 -> "1 device connected"
                                    connectedCount > 1 -> "$connectedCount devices connected"
                                    errorDevices.isNotEmpty() -> "0 connected • ${errorDevices.size} failed"
                                    else -> "No devices connected"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = when {
                                    connectedCount > 0 -> Color(0xFF2E7D32)
                                    errorDevices.isNotEmpty() -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.outline
                                }
                            )
                        }
                    }
                },
                actions = {
                    if (hasAppSessions) {
                        OutlinedButton(
                            onClick = { btManager.disconnectAllAppSessions() },
                            modifier = Modifier.padding(end = 4.dp),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("Close App Links", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    IconButton(onClick = { openBluetoothSettings(context) }) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Open Bluetooth Settings"
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            val horizontalPad = if (maxWidth > 600.dp) 24.dp else 12.dp
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 720.dp)
            ) {
                if (!btManager.isBluetoothSupported) {
                    StatusBanner(
                        title = "Bluetooth Not Supported",
                        message = "This device does not support Bluetooth hardware."
                    )
                    return@Column
                }

                if (!permissionsGranted) {
                    StatusBanner(
                        title = "Allow Bluetooth Access",
                        message = "Tap below so the app can detect connected devices and scan nearby.",
                        actionLabel = "Grant Permissions",
                        onAction = { permissionLauncher.launch(requiredBluetoothPermissions()) }
                    )
                } else if (!isBluetoothEnabled) {
                    StatusBanner(
                        title = "Bluetooth is Off",
                        message = "Turn on Bluetooth to detect connected earbuds and scan nearby devices.",
                        actionLabel = "Turn On Bluetooth",
                        onAction = {
                            enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                        }
                    )
                }

                TabRow(selectedTabIndex = selectedTab) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        text = { Text("Connected ($connectedCount)") },
                        icon = { Icon(Icons.Default.BluetoothConnected, contentDescription = null) }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = { Text("Devices (${discoveredList.size})") },
                        icon = {
                            Icon(
                                Icons.AutoMirrored.Filled.BluetoothSearching,
                                contentDescription = null
                            )
                        }
                    )
                    Tab(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        text = { Text("Logs") },
                        icon = { Icon(Icons.Default.Bluetooth, contentDescription = null) }
                    )
                }

                when (selectedTab) {
                    0 -> ConnectedTab(
                        connectedDevices = connectedDevices,
                        connectingDevices = connectingDevices,
                        errorDevices = errorDevices,
                        writableDevices = writableDevices,
                        selectedTargets = effectiveTargets,
                        messageText = messageText,
                        horizontalPadding = horizontalPad,
                        onToggleTarget = { address ->
                            selectedTargets = if (address in selectedTargets) {
                                selectedTargets - address
                            } else {
                                selectedTargets + address
                            }
                        },
                        onMessageChange = { messageText = it },
                        onSend = {
                            val trimmed = messageText.trim()
                            if (trimmed.isNotEmpty() && effectiveTargets.isNotEmpty()) {
                                btManager.sendToTargets(effectiveTargets, trimmed)
                                messageText = ""
                            }
                        },
                        onDisconnectApp = { btManager.disconnect(it) },
                        onRetry = { btManager.retry(it) },
                        onDismissIssue = { btManager.dismissIssue(it) },
                        onOpenBluetoothSettings = { openBluetoothSettings(context) },
                        onGoToScan = { selectedTab = 1 }
                    )
                    1 -> DevicesTab(
                        devices = discoveredList,
                        managedMap = managedMap,
                        isScanning = isScanning,
                        horizontalPadding = horizontalPad,
                        onToggleScan = {
                            if (permissionsGranted && isBluetoothEnabled) {
                                if (isScanning) btManager.stopScan() else btManager.startScan()
                            } else if (!permissionsGranted) {
                                permissionLauncher.launch(requiredBluetoothPermissions())
                            }
                        },
                        onRefresh = {
                            if (permissionsGranted) {
                                btManager.loadBondedDevices()
                            }
                        },
                        onOpenBluetoothSettings = { openBluetoothSettings(context) },
                        onConnect = { device, forceSpp -> btManager.connect(device, forceSpp) },
                        onDisconnectApp = { btManager.disconnect(it) }
                    )
                    2 -> LogsTab(
                        logs = logs,
                        horizontalPadding = horizontalPad,
                        onClear = { btManager.clearLogs() }
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusBanner(
    title: String,
    message: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(12.dp),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(4.dp))
            Text(message, style = MaterialTheme.typography.bodyMedium)
            if (actionLabel != null && onAction != null) {
                Spacer(modifier = Modifier.height(12.dp))
                Button(onClick = onAction, shape = RoundedCornerShape(10.dp)) {
                    Text(actionLabel)
                }
            }
        }
    }
}

@Composable
private fun StatusDot(state: ConnectionState) {
    val color = when (state) {
        ConnectionState.CONNECTED -> Color(0xFF2E7D32)
        ConnectionState.CONNECTING -> Color(0xFFF57C00)
        ConnectionState.ERROR -> Color(0xFFD32F2F)
        ConnectionState.DISCONNECTED -> Color(0xFF9E9E9E)
    }
    Box(
        modifier = Modifier
            .size(10.dp)
            .clip(CircleShape)
            .background(color)
    )
}

@Composable
private fun ConnectedTab(
    connectedDevices: List<ManagedDevice>,
    connectingDevices: List<ManagedDevice>,
    errorDevices: List<ManagedDevice>,
    writableDevices: List<ManagedDevice>,
    selectedTargets: Set<String>,
    messageText: String,
    horizontalPadding: Dp,
    onToggleTarget: (String) -> Unit,
    onMessageChange: (String) -> Unit,
    onSend: () -> Unit,
    onDisconnectApp: (String) -> Unit,
    onRetry: (String) -> Unit,
    onDismissIssue: (String) -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onGoToScan: () -> Unit
) {
    val hasAnyItem = connectedDevices.isNotEmpty() || connectingDevices.isNotEmpty() || errorDevices.isNotEmpty()
    val hasWritableChannel = writableDevices.isNotEmpty()
    val canSendNow = hasWritableChannel && selectedTargets.isNotEmpty() && messageText.isNotBlank()

    val placeholderText = when {
        !hasWritableChannel -> "No writable data channel"
        selectedTargets.isEmpty() -> "Select a target device above..."
        selectedTargets.size == 1 -> {
            val targetName = writableDevices.firstOrNull { it.address in selectedTargets }?.name
            if (targetName != null) "Send to $targetName..." else "Send message..."
        }
        else -> "Send to ${selectedTargets.size} selected devices..."
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (!hasAnyItem) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Bluetooth,
                        contentDescription = null,
                        modifier = Modifier.size(36.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    "No devices connected",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    "Audio devices connected in your phone's Bluetooth Settings appear here automatically. You can also scan for BLE or SPP devices.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.outline,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = onGoToScan, shape = RoundedCornerShape(12.dp)) {
                        Icon(
                            Icons.AutoMirrored.Filled.BluetoothSearching,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Find Devices")
                    }
                    OutlinedButton(onClick = onOpenBluetoothSettings, shape = RoundedCornerShape(12.dp)) {
                        Text("BT Settings")
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (connectedDevices.isNotEmpty()) {
                    item(key = "header-connected") {
                        SectionHeader("Connected (${connectedDevices.size})")
                    }
                    items(connectedDevices, key = { "conn-${it.address}" }) { device ->
                        ConnectedDeviceCard(
                            device = device,
                            showTargetToggle = writableDevices.size > 1 && device.canSendData,
                            isSelectedTarget = device.address in selectedTargets,
                            onToggleTarget = { onToggleTarget(device.address) },
                            onDisconnectApp = { onDisconnectApp(device.address) },
                            onRetry = { onRetry(device.address) },
                            onDismissIssue = { onDismissIssue(device.address) },
                            onOpenBluetoothSettings = onOpenBluetoothSettings
                        )
                    }
                }

                if (connectingDevices.isNotEmpty()) {
                    item(key = "header-connecting") {
                        SectionHeader("Connecting (${connectingDevices.size})")
                    }
                    items(connectingDevices, key = { "ing-${it.address}" }) { device ->
                        ConnectedDeviceCard(
                            device = device,
                            showTargetToggle = false,
                            isSelectedTarget = false,
                            onToggleTarget = {},
                            onDisconnectApp = { onDisconnectApp(device.address) },
                            onRetry = { onRetry(device.address) },
                            onDismissIssue = { onDismissIssue(device.address) },
                            onOpenBluetoothSettings = onOpenBluetoothSettings
                        )
                    }
                }

                if (errorDevices.isNotEmpty()) {
                    item(key = "header-errors") {
                        SectionHeader("Connection Issues (${errorDevices.size})")
                    }
                    items(errorDevices, key = { "err-${it.address}" }) { device ->
                        ConnectedDeviceCard(
                            device = device,
                            showTargetToggle = false,
                            isSelectedTarget = false,
                            onToggleTarget = {},
                            onDisconnectApp = { onDisconnectApp(device.address) },
                            onRetry = { onRetry(device.address) },
                            onDismissIssue = { onDismissIssue(device.address) },
                            onOpenBluetoothSettings = onOpenBluetoothSettings
                        )
                    }
                }
            }

            if (connectedDevices.isNotEmpty()) {
                Surface(tonalElevation = 4.dp) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = horizontalPadding, vertical = 10.dp)
                    ) {
                        if (!hasWritableChannel) {
                            Text(
                                text = "Connected for audio/read-only. Messaging works on SPP or writable BLE devices.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.padding(bottom = 6.dp)
                            )
                        } else if (writableDevices.size > 1 && selectedTargets.isEmpty()) {
                            Text(
                                text = "Tap \"Send target\" on each device you want to message.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.padding(bottom = 6.dp)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = messageText,
                                onValueChange = onMessageChange,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                enabled = hasWritableChannel && selectedTargets.isNotEmpty(),
                                placeholder = {
                                    Text(
                                        text = placeholderText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                singleLine = true
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Button(
                                onClick = onSend,
                                shape = RoundedCornerShape(12.dp),
                                enabled = canSendNow
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.outline,
        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp, start = 4.dp)
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnectedDeviceCard(
    device: ManagedDevice,
    showTargetToggle: Boolean,
    isSelectedTarget: Boolean,
    onToggleTarget: () -> Unit,
    onDisconnectApp: () -> Unit,
    onRetry: () -> Unit,
    onDismissIssue: () -> Unit,
    onOpenBluetoothSettings: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatusDot(state = device.state)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = device.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = device.address,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.outline,
                            maxLines = 1
                        )
                    }
                }
                when {
                    device.state == ConnectionState.ERROR -> IconButton(onClick = onDismissIssue) {
                        Icon(Icons.Default.Close, contentDescription = "Dismiss")
                    }
                    device.hasAppSession -> IconButton(onClick = onDisconnectApp) {
                        Icon(Icons.Default.Close, contentDescription = "Disconnect app link")
                    }
                    device.isSystemConnected -> OutlinedButton(
                        onClick = onOpenBluetoothSettings,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text("Settings", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                AssistChip(
                    onClick = {},
                    label = { Text(if (device.state == ConnectionState.ERROR) "Failed" else device.state.label) }
                )
                if (device.activeProfiles.isNotEmpty()) {
                    device.activeProfiles.forEach { profile ->
                        val label = when (profile) {
                            "A2DP" -> "Audio (A2DP)"
                            "HFP" -> "Call (HFP)"
                            "SPP" -> "Classic SPP"
                            "BLE" -> "BLE"
                            else -> profile
                        }
                        AssistChip(onClick = {}, label = { Text(label) })
                    }
                } else {
                    AssistChip(onClick = {}, label = { Text(device.type.label) })
                }
                if (device.servicesCount > 0) {
                    AssistChip(onClick = {}, label = { Text("${device.servicesCount} services") })
                }
                if (showTargetToggle) {
                    FilterChip(
                        selected = isSelectedTarget,
                        onClick = onToggleTarget,
                        label = { Text("Send target") },
                        leadingIcon = if (isSelectedTarget) {
                            {
                                Icon(
                                    Icons.Default.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        } else {
                            null
                        }
                    )
                }
            }
            if (device.lastMessage != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Last message: ${device.lastMessage}",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (device.errorMessage != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = device.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (device.isAudioDevice && !device.supportsSpp) {
                        Button(onClick = onOpenBluetoothSettings, shape = RoundedCornerShape(10.dp)) {
                            Text("Open BT Settings")
                        }
                        OutlinedButton(onClick = onRetry, shape = RoundedCornerShape(10.dp)) {
                            Text("Try SPP")
                        }
                    } else {
                        Button(onClick = onRetry, shape = RoundedCornerShape(10.dp)) {
                            Text("Retry")
                        }
                    }
                    OutlinedButton(onClick = onDismissIssue, shape = RoundedCornerShape(10.dp)) {
                        Text("Dismiss")
                    }
                }
            }
        }
    }
}

@Composable
private fun DevicesTab(
    devices: List<DiscoveredDevice>,
    managedMap: Map<String, ManagedDevice>,
    isScanning: Boolean,
    horizontalPadding: Dp,
    onToggleScan: () -> Unit,
    onRefresh: () -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onConnect: (DiscoveredDevice, Boolean) -> Unit,
    onDisconnectApp: (String) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = horizontalPadding, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onToggleScan,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp)
            ) {
                if (isScanning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Stop Scan")
                } else {
                    Icon(
                        Icons.AutoMirrored.Filled.BluetoothSearching,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Scan Nearby")
                }
            }
            OutlinedButton(
                onClick = onRefresh,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh devices", modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Refresh")
            }
        }

        if (devices.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No devices found yet. Tap Scan Nearby or Refresh.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.outline,
                    textAlign = TextAlign.Center
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(devices, key = { it.address }) { device ->
                    val managed = managedMap[device.address]
                    val isConnected = device.isSystemConnected || managed?.state == ConnectionState.CONNECTED
                    val isConnecting = managed?.state == ConnectionState.CONNECTING
                    val isFailed = managed?.state == ConnectionState.ERROR
                    val hasAppConnected = managed?.hasAppSession == true && managed.state == ConnectionState.CONNECTED

                    val displayState = when {
                        isConnected -> ConnectionState.CONNECTED
                        isConnecting -> ConnectionState.CONNECTING
                        isFailed -> ConnectionState.ERROR
                        else -> ConnectionState.DISCONNECTED
                    }

                    val statusText = when {
                        isConnected -> {
                            val profileLabels = (managed?.activeProfiles ?: device.activeProfiles)
                                .map {
                                    when (it) {
                                        "A2DP" -> "Audio"
                                        "HFP" -> "Call"
                                        "SPP" -> "SPP"
                                        "BLE" -> "BLE"
                                        else -> it
                                    }
                                }
                            if (profileLabels.isNotEmpty()) {
                                "Connected • ${profileLabels.joinToString(" + ")}"
                            } else {
                                "Connected"
                            }
                        }
                        isConnecting -> "Connecting..."
                        isFailed -> "Failed"
                        device.isBonded -> "Not Connected"
                        else -> "Not Paired"
                    }

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                StatusDot(state = displayState)
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = device.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = statusText,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = when (displayState) {
                                            ConnectionState.CONNECTED -> Color(0xFF2E7D32)
                                            ConnectionState.CONNECTING -> Color(0xFFF57C00)
                                            ConnectionState.ERROR -> MaterialTheme.colorScheme.error
                                            ConnectionState.DISCONNECTED -> MaterialTheme.colorScheme.outline
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = buildString {
                                            append(device.type.label)
                                            if (device.rssi != null) append(" • ${device.rssi} dBm")
                                            append(" • ${device.address}")
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.outline,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            when {
                                hasAppConnected -> OutlinedButton(
                                    onClick = { onDisconnectApp(device.address) },
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        contentColor = MaterialTheme.colorScheme.error
                                    )
                                ) {
                                    Text("Disconnect")
                                }
                                isConnecting -> CircularProgressIndicator(
                                    modifier = Modifier.size(24.dp),
                                    strokeWidth = 2.dp
                                )
                                isConnected && device.isSystemConnected -> Column(
                                    horizontalAlignment = Alignment.End
                                ) {
                                    OutlinedButton(
                                        onClick = onOpenBluetoothSettings,
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        Text("Settings", style = MaterialTheme.typography.labelMedium)
                                    }
                                    if (device.isAudioDevice && device.isBonded) {
                                        TextButton(
                                            onClick = { onConnect(device, true) },
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                        ) {
                                            Text(
                                                if (device.supportsSpp) "Connect SPP" else "Try SPP",
                                                style = MaterialTheme.typography.labelSmall
                                            )
                                        }
                                    }
                                }
                                device.isAudioDevice && !device.supportsSpp -> Column(
                                    horizontalAlignment = Alignment.End
                                ) {
                                    OutlinedButton(
                                        onClick = onOpenBluetoothSettings,
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        Text("BT Settings", style = MaterialTheme.typography.labelMedium)
                                    }
                                    if (device.isBonded) {
                                        TextButton(
                                            onClick = { onConnect(device, true) },
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                        ) {
                                            Text("Try SPP", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                                device.type == ConnectionType.BLE -> Button(
                                    onClick = { onConnect(device, false) },
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Text(if (isFailed) "Retry" else "Connect")
                                }
                                else -> Button(
                                    onClick = { onConnect(device, true) },
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Text(if (isFailed) "Retry SPP" else "Connect SPP")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LogsTab(
    logs: List<LogEntry>,
    horizontalPadding: Dp,
    onClear: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = horizontalPadding, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Activity Logs",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            IconButton(onClick = onClear) {
                Icon(Icons.Default.DeleteOutline, contentDescription = "Clear logs")
            }
        }

        if (logs.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No activity yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(logs) { entry ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = "${entry.timestamp} • ${entry.deviceName}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (entry.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = entry.message,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}
