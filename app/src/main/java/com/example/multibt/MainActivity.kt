package com.example.multibt

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.BluetoothSearching
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.multibt.ui.theme.MultiBTConnectTheme

class MainActivity : ComponentActivity() {

    private lateinit var btManager: MultiBluetoothManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        btManager = MultiBluetoothManager(applicationContext)

        setContent {
            MultiBTConnectTheme {
                MultiBluetoothApp(btManager = btManager)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        btManager.release()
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MultiBluetoothApp(btManager: MultiBluetoothManager) {
    val context = LocalContext.current
    var permissionsGranted by remember {
        mutableStateOf(
            requiredBluetoothPermissions().all {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }
        )
    }

    val isScanning by btManager.isScanning.collectAsState()
    val discoveredMap by btManager.discoveredDevices.collectAsState()
    val managedMap by btManager.managedDevices.collectAsState()
    val logs by btManager.logs.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var messageText by remember { mutableStateOf("") }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        permissionsGranted = results.values.all { it }
        if (permissionsGranted && btManager.isBluetoothEnabled) {
            btManager.loadBondedDevices()
        }
    }

    val enableBtLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (permissionsGranted && btManager.isBluetoothEnabled) {
            btManager.loadBondedDevices()
        }
    }

    LaunchedEffect(permissionsGranted) {
        if (permissionsGranted && btManager.isBluetoothEnabled) {
            btManager.loadBondedDevices()
        }
    }

    val managedList = managedMap.values.toList()
    val connectedCount = managedList.count { it.state == ConnectionState.CONNECTED }
    val discoveredList = discoveredMap.values.sortedWith(
        compareByDescending<DiscoveredDevice> { it.isBonded }
            .thenByDescending { it.rssi ?: Int.MIN_VALUE }
    )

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
                                text = if (connectedCount == 1) "1 device connected" else "$connectedCount devices connected",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (connectedCount > 0) Color(0xFF2E7D32) else MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                },
                actions = {
                    if (connectedCount > 0) {
                        OutlinedButton(
                            onClick = { btManager.disconnectAll() },
                            modifier = Modifier.padding(end = 8.dp),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("Disconnect All", style = MaterialTheme.typography.labelMedium)
                        }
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
                        message = "Tap below so the app can find and connect to your Bluetooth devices.",
                        actionLabel = "Grant Permissions",
                        onAction = { permissionLauncher.launch(requiredBluetoothPermissions()) }
                    )
                } else if (!btManager.isBluetoothEnabled) {
                    StatusBanner(
                        title = "Bluetooth is Off",
                        message = "Turn on Bluetooth to scan and connect multiple devices.",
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
                        text = { Text("Connected (${managedList.size})") },
                        icon = { Icon(Icons.Default.BluetoothConnected, contentDescription = null) }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = { Text("Devices (${discoveredList.size})") },
                        icon = { Icon(Icons.Default.BluetoothSearching, contentDescription = null) }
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
                        devices = managedList,
                        messageText = messageText,
                        horizontalPadding = horizontalPad,
                        onMessageChange = { messageText = it },
                        onBroadcast = {
                            val trimmed = messageText.trim()
                            if (trimmed.isNotEmpty()) {
                                btManager.broadcastMessage(trimmed)
                                messageText = ""
                            }
                        },
                        onDisconnect = { btManager.disconnect(it) },
                        onGoToScan = { selectedTab = 1 }
                    )
                    1 -> DevicesTab(
                        devices = discoveredList,
                        managedMap = managedMap,
                        isScanning = isScanning,
                        horizontalPadding = horizontalPad,
                        onToggleScan = {
                            if (permissionsGranted && btManager.isBluetoothEnabled) {
                                if (isScanning) btManager.stopScan() else btManager.startScan()
                            } else if (!permissionsGranted) {
                                permissionLauncher.launch(requiredBluetoothPermissions())
                            }
                        },
                        onRefreshBonded = {
                            if (permissionsGranted && btManager.isBluetoothEnabled) {
                                btManager.loadBondedDevices()
                            }
                        },
                        onConnect = { btManager.connect(it) },
                        onDisconnect = { btManager.disconnect(it) }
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
    devices: List<ManagedDevice>,
    messageText: String,
    horizontalPadding: androidx.compose.ui.unit.Dp,
    onMessageChange: (String) -> Unit,
    onBroadcast: () -> Unit,
    onDisconnect: (String) -> Unit,
    onGoToScan: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        if (devices.isEmpty()) {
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
                    "Tap Find Devices to scan and connect to 1 or more Bluetooth devices at the same time.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.outline,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(20.dp))
                Button(onClick = onGoToScan, shape = RoundedCornerShape(12.dp)) {
                    Icon(Icons.Default.BluetoothSearching, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Find Devices")
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(devices, key = { it.address }) { device ->
                    ConnectedDeviceCard(device = device, onDisconnect = { onDisconnect(device.address) })
                }
            }

            Surface(tonalElevation = 4.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = horizontalPadding, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = messageText,
                        onValueChange = onMessageChange,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        placeholder = { Text("Send message to all devices...") },
                        singleLine = true
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = onBroadcast,
                        shape = RoundedCornerShape(12.dp),
                        enabled = messageText.isNotBlank() && devices.any { it.state == ConnectionState.CONNECTED }
                    ) {
                        Icon(Icons.Default.Send, contentDescription = "Send to all")
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectedDeviceCard(
    device: ManagedDevice,
    onDisconnect: () -> Unit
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
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = device.address,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                }
                IconButton(onClick = onDisconnect) {
                    Icon(Icons.Default.Close, contentDescription = "Disconnect")
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = {}, label = { Text(device.type.label) })
                AssistChip(onClick = {}, label = { Text(device.state.label) })
                if (device.servicesCount > 0) {
                    AssistChip(onClick = {}, label = { Text("${device.servicesCount} services") })
                }
            }
            if (device.lastMessage != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Last message: ${device.lastMessage}",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            if (device.errorMessage != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = device.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun DevicesTab(
    devices: List<DiscoveredDevice>,
    managedMap: Map<String, ManagedDevice>,
    isScanning: Boolean,
    horizontalPadding: androidx.compose.ui.unit.Dp,
    onToggleScan: () -> Unit,
    onRefreshBonded: () -> Unit,
    onConnect: (DiscoveredDevice) -> Unit,
    onDisconnect: (String) -> Unit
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
                    Icon(Icons.Default.BluetoothSearching, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Scan Nearby")
                }
            }
            OutlinedButton(
                onClick = onRefreshBonded,
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh paired devices", modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Paired")
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(devices, key = { it.address }) { device ->
                val managed = managedMap[device.address]
                val isConnected = managed?.state == ConnectionState.CONNECTED
                val isConnecting = managed?.state == ConnectionState.CONNECTING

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
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = device.name,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = buildString {
                                    append(device.type.label)
                                    if (device.isBonded) append(" • Paired")
                                    if (device.rssi != null) append(" • ${device.rssi} dBm")
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        when {
                            isConnected -> OutlinedButton(
                                onClick = { onDisconnect(device.address) },
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error
                                )
                            ) {
                                Text("Disconnect")
                            }
                            isConnecting -> CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                            else -> Button(
                                onClick = { onConnect(device) },
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text("Connect")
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
    horizontalPadding: androidx.compose.ui.unit.Dp,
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
                            color = if (entry.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = entry.message,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
    }
}
