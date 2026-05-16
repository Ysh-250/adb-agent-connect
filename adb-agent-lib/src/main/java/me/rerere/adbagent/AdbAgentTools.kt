package me.rerere.adbagent

import kotlinx.serialization.json.*

/**
 * ADB Agent Tools - AI-accessible tools for Wireless Debugging.
 *
 * These tools allow an AI agent to autonomously:
 * 1. Auto-connect to the local ADB daemon (same device)
 * 2. Pair with a new device using the pairing code
 * 3. Execute shell commands over the ADB connection
 * 4. Check connection status and disconnect
 *
 * ## Typical AI workflow:
 *
 * ```
 * 1. User says: "Connect wireless debugging" or provides pairing info
 * 2. AI calls adb_auto_connect (no params needed)
 * 3. If that fails, AI asks user for pairing port + code
 * 4. AI calls adb_pair_and_connect with the provided info
 * 5. On success, AI can now call adb_execute for any shell command
 * ```
 *
 * ## Usage:
 *
 * ```kotlin
 * // 1. Get the manager
 * val manager = AdbAgentManager.getInstance(context)
 *
 * // 2. Create tool definitions
 * val tools = AdbAgentTools(manager)
 *
 * // 3. Register tools with your AI framework
 * val toolList = tools.getTools()
 * // ... convert to your framework's tool format ...
 * ```
 */
class AdbAgentTools(private val adbManager: AdbConnectionManager) {

    /**
     * Auto-connect to the local ADB daemon (same device).
     *
     * This tool should be tried FIRST before asking the user for pairing info.
     * It succeeds if the device was previously paired.
     *
     * Requires no parameters.
     */
    val autoConnectTool = AgentTool(
        name = "adb_auto_connect",
        description = """
            Auto-connect to the local ADB daemon on the same device.
            
            Tries multiple strategies:
            1. Direct localhost:5555 connection
            2. mDNS service discovery (Android 11+)
            3. WiFi IP with common ports
            
            Use this tool first when the user asks to connect wireless debugging.
            If this fails, use adb_pair_and_connect with the user's pairing information.
            
            No parameters required.
        """.trimIndent().replace("\n", " "),
        parameters = emptyMap(),
        requiredParams = emptyList(),
        execute = { _ ->
            val success = adbManager.autoConnectLocal()
            if (success) {
                val devices = adbManager.getConnectedDevices()
                AgentToolResult(
                    success = true,
                    data = mapOf(
                        "success" to "true",
                        "host" to (devices.firstOrNull()?.host ?: "unknown"),
                        "port" to (devices.firstOrNull()?.port?.toString() ?: "0"),
                        "message" to "Successfully connected to local ADB daemon. Shell commands are now available via adb_execute."
                    )
                )
            } else {
                AgentToolResult(
                    success = false,
                    data = mapOf(
                        "success" to "false",
                        "error" to "Auto-connect failed. Device may not be paired. " +
                                "Use adb_pair_and_connect with the pairing port and 6-digit code " +
                                "from Settings > Developer Options > Wireless Debugging > Pair with pairing code."
                    )
                )
            }
        }
    )

    /**
     * One-step pair and connect (recommended for first-time setup).
     *
     * Requires pairing_port and pairing_code from the user.
     * The user gets these from:
     * Settings > Developer Options > Wireless Debugging > Pair with pairing code
     */
    val pairAndConnectTool = AgentTool(
        name = "adb_pair_and_connect",
        description = """
            One-step pair and connect via Wireless Debugging.
            
            Use this tool when auto-connect fails and the user provides pairing info.
            
            Parameters:
            - host: IP address (default "127.0.0.1" for same device)
            - pairing_port: Port shown in "Pair with pairing code" dialog
            - pairing_code: 6-digit code from the dialog (expires in 30-60 seconds)
            
            On success, ADB is connected and ready for shell commands.
        """.trimIndent().replace("\n", " "),
        parameters = mapOf(
            "host" to ParameterDef(
                type = "string",
                description = "Device IP (default 127.0.0.1 for same device)",
                defaultValue = "127.0.0.1"
            ),
            "pairing_port" to ParameterDef(
                type = "integer",
                description = "Pairing port from the dialog",
                required = true
            ),
            "pairing_code" to ParameterDef(
                type = "string",
                description = "6-digit pairing code from the dialog",
                required = true
            )
        ),
        requiredParams = listOf("pairing_port", "pairing_code"),
        execute = { params ->
            val host = params["host"]?.jsonPrimitive?.contentOrNull ?: "127.0.0.1"
            val pairingPort = params["pairing_port"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                ?: return@AgentTool AgentToolResult(false, mapOf("error" to "pairing_port is required"))
            val pairingCode = params["pairing_code"]?.jsonPrimitive?.contentOrNull
                ?: return@AgentTool AgentToolResult(false, mapOf("error" to "pairing_code is required"))

            val success = adbManager.pairAndConnect(host, pairingPort, pairingCode)
            if (success) {
                val devices = adbManager.getConnectedDevices()
                AgentToolResult(
                    success = true,
                    data = mapOf(
                        "success" to "true",
                        "host" to host,
                        "connected_port" to (devices.firstOrNull()?.port?.toString() ?: "0"),
                        "message" to "Pairing and connection successful! ADB is ready for shell commands."
                    )
                )
            } else {
                AgentToolResult(
                    success = false,
                    data = mapOf(
                        "success" to "false",
                        "error" to "Pairing or connection failed. Check: 1) pairing code is correct and not expired 2) Wireless Debugging is enabled"
                    )
                )
            }
        }
    )

    /**
     * Execute a shell command over the ADB connection.
     *
     * This is the main tool for device interaction after connection.
     * Supports all shell features: pipes, chaining, redirection, etc.
     */
    val executeTool = AgentTool(
        name = "adb_execute",
        description = """
            Execute a shell command via Wireless ADB (system-level access).
            
            IMPORTANT: You MUST connect ADB first before using this tool.
            Typical workflow:
            1. Check connection: adb_list_devices
            2. If not connected: adb_auto_connect
            3. If auto-connect fails: ask user for pairing info, use adb_pair_and_connect
            4. Once connected: adb_execute with your command
            
            Useful for:
            - File operations: ls, cat, rm, mv, cp, chmod, find, grep
            - App management: pm list packages, pm install, pm uninstall, pm grant
            - System queries: dumpsys, getprop, settings, content
            - Network operations: ping, ifconfig, netstat
            - Process management: ps, kill, top
            - UI simulation: input keyevent, input tap, input swipe
            
            Supports pipes (|), chaining (;, &&, ||), and all shell features.
            
            Parameters:
            - command: Shell command to execute
            - timeout: Timeout in ms (default 10000, max 30000)
        """.trimIndent().replace("\n", " "),
        parameters = mapOf(
            "command" to ParameterDef(
                type = "string",
                description = "Shell command to execute",
                required = true
            ),
            "timeout" to ParameterDef(
                type = "integer",
                description = "Timeout in ms (default 10000, max 30000)",
                defaultValue = "10000"
            )
        ),
        requiredParams = listOf("command"),
        execute = { params ->
            val command = params["command"]?.jsonPrimitive?.contentOrNull
                ?: return@AgentTool AgentToolResult(false, mapOf("error" to "command is required"))
            val timeout = params["timeout"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 10000
            val safeTimeout = timeout.coerceIn(1000, 30000)

            val result = adbManager.executeCommand(command, safeTimeout)
            AgentToolResult(
                success = result.exitCode == 0,
                data = mapOf(
                    "exit_code" to result.exitCode.toString(),
                    "output" to result.output,
                    "error" to result.error
                )
            )
        }
    )

    /**
     * Check connection status.
     */
    val listDevicesTool = AgentTool(
        name = "adb_list_devices",
        description = "List all connected ADB devices and their states.",
        parameters = emptyMap(),
        requiredParams = emptyList(),
        execute = { _ ->
            val devices = adbManager.getConnectedDevices()
            AgentToolResult(
                success = true,
                data = mapOf(
                    "connected" to (if (devices.isNotEmpty()) "true" else "false"),
                    "device_count" to devices.size.toString(),
                    "devices" to devices.joinToString("; ") { "${it.host}:${it.port} (${it.state.name})" }
                )
            )
        }
    )

    /**
     * Disconnect from ADB.
     */
    val disconnectTool = AgentTool(
        name = "adb_disconnect",
        description = "Disconnect from the current ADB device.",
        parameters = emptyMap(),
        requiredParams = emptyList(),
        execute = { _ ->
            adbManager.disconnectDevice()
            AgentToolResult(
                success = true,
                data = mapOf("message" to "Disconnected from ADB device")
            )
        }
    )

    /**
     * Get all ADB tools.
     *
     * Register these with your AI framework.
     * Each framework has its own tool format — use an adapter to convert [AgentTool] to it.
     */
    fun getTools(): List<AgentTool> = listOf(
        autoConnectTool,
        pairAndConnectTool,
        executeTool,
        listDevicesTool,
        disconnectTool
    )
}
