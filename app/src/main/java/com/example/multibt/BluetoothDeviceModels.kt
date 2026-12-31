package com.example.multibt

enum class ConnectionType(val label: String) {
    BLE("BLE"),
    CLASSIC("Classic SPP"),
    AUDIO("Audio (A2DP/HFP)")
}

enum class ConnectionState(val label: String) {
    DISCONNECTED("Not Connected"),
    CONNECTING("Connecting..."),
    CONNECTED("Connected"),
    ERROR("Error")
}

data class DiscoveredDevice(
    val address: String,
    val name: String,
    val type: ConnectionType,
    val rssi: Int? = null,
    val isBonded: Boolean = false,
    val isAudioDevice: Boolean = false,
    val supportsSpp: Boolean = false,
    val isSystemConnected: Boolean = false,
    val activeProfiles: Set<String> = emptySet()
)

data class ManagedDevice(
    val address: String,
    val name: String,
    val type: ConnectionType,
    val state: ConnectionState = ConnectionState.DISCONNECTED,
    val rssi: Int? = null,
    val servicesCount: Int = 0,
    val lastMessage: String? = null,
    val errorMessage: String? = null,
    val isSystemConnected: Boolean = false,
    val hasAppSession: Boolean = false,
    val activeProfiles: Set<String> = emptySet(),
    val canSendData: Boolean = false,
    val isAudioDevice: Boolean = false,
    val supportsSpp: Boolean = false
)

data class LogEntry(
    val timestamp: String,
    val deviceName: String,
    val message: String,
    val isError: Boolean = false
)
