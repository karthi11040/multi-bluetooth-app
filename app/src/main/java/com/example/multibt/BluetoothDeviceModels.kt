package com.example.multibt

enum class ConnectionType(val label: String) {
    BLE("BLE"),
    CLASSIC("Classic SPP")
}

enum class ConnectionState(val label: String) {
    DISCONNECTED("Disconnected"),
    CONNECTING("Connecting..."),
    CONNECTED("Connected"),
    ERROR("Error")
}

data class DiscoveredDevice(
    val address: String,
    val name: String,
    val type: ConnectionType,
    val rssi: Int? = null,
    val isBonded: Boolean = false
)

data class ManagedDevice(
    val address: String,
    val name: String,
    val type: ConnectionType,
    val state: ConnectionState = ConnectionState.DISCONNECTED,
    val rssi: Int? = null,
    val servicesCount: Int = 0,
    val lastMessage: String? = null,
    val errorMessage: String? = null
)

data class LogEntry(
    val timestamp: String,
    val deviceName: String,
    val message: String,
    val isError: Boolean = false
)
