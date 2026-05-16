package me.rerere.adbagent

/**
 * ADB connection manager interface.
 *
 * Defines the contract for managing Wireless Debugging (ADB over TCP) connections
 * on Android devices. Implementations handle:
 * - Auto-connection via mDNS discovery and localhost probing
 * - Pairing with SPAKE2 protocol (Android 11+)
 * - Persistent shell stream for command execution
 *
 * This interface is designed to be exposed as tools for AI agents,
 * enabling the AI to autonomously connect and control the device.
 */
interface AdbConnectionManager {
    /**
     * Connect to an ADB device at the specified host and port.
     *
     * @param host IP address or hostname of the device
     * @param port ADB daemon port (default 5555)
     * @return true if connected successfully
     */
    suspend fun connectToDevice(host: String, port: Int = 5555): Boolean

    /**
     * Auto-connect to the local ADB daemon on the same device.
     *
     * Tries multiple strategies in order:
     * 1. Direct localhost:5555 connection
     * 2. mDNS service discovery (Android 11+)
     * 3. WiFi IP with common ports (5555, 5554)
     *
     * @return true if any strategy succeeds
     * @throws AdbPairingRequiredException if the device needs pairing first
     */
    suspend fun autoConnectLocal(): Boolean

    /**
     * One-step pair and connect (recommended for first-time setup).
     *
     * Performs SPAKE2-based pairing, then automatically connects using
     * the best available method (localhost, mDNS, or WiFi IP).
     *
     * @param host IP address (use "127.0.0.1" for same device)
     * @param pairingPort Port shown in the "Pair with pairing code" dialog
     * @param pairingCode 6-digit pairing code from the dialog
     * @return true if pairing and connection both succeed
     */
    suspend fun pairAndConnect(host: String, pairingPort: Int, pairingCode: String): Boolean

    /**
     * Pair with a new device (connection not included).
     *
     * Users should prefer [pairAndConnect] for convenience.
     * After successful pairing, use [connectToDevice] or [autoConnectLocal] to connect.
     *
     * @param host IP address
     * @param port Pairing port from the dialog
     * @param pairingCode 6-digit pairing code
     * @return true if paired successfully
     */
    suspend fun pairDevice(host: String, port: Int, pairingCode: String): Boolean

    /**
     * Disconnect from the current ADB device.
     * Closes the persistent shell stream and underlying TCP connection.
     */
    fun disconnectDevice()

    /**
     * Check if currently connected to an ADB device.
     */
    fun isDeviceConnected(): Boolean

    /**
     * Get information about currently connected devices.
     */
    fun getConnectedDevices(): List<AdbDeviceInfo>

    /**
     * Execute a shell command over the persistent ADB shell stream.
     *
     * Uses a long-lived shell stream with background read thread and
     * polling-based completion detection (200ms + 500ms stability heuristic).
     * This avoids the blocking read() timeout issues of per-command streams.
     *
     * @param command Shell command to execute
     * @param timeoutMs Timeout in milliseconds (default 10000, max 30000)
     * @return Command result with exit code, stdout, and stderr
     */
    suspend fun executeCommand(command: String, timeoutMs: Long = 10000): AdbCommandResult
}

/**
 * Information about a connected ADB device.
 */
data class AdbDeviceInfo(
    val host: String,
    val port: Int,
    val state: ConnectionState
)

/**
 * Result of executing a shell command over ADB.
 */
data class AdbCommandResult(
    val exitCode: Int,
    val output: String,
    val error: String
)

/**
 * Connection state of an ADB device.
 */
enum class ConnectionState {
    CONNECTING,
    CONNECTED,
    DISCONNECTED,
    ERROR
}
