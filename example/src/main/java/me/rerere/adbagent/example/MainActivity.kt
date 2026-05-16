package me.rerere.adbagent.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.rerere.adbagent.AdbAgentManager
import me.rerere.adbagent.AdbAgentTools
import me.rerere.adbagent.AgentTool
import kotlinx.serialization.json.*

/**
 * Minimal example demonstrating how to use the ADB Agent Connect library.
 *
 * This shows:
 * 1. Getting the AdbAgentManager instance
 * 2. Creating AdbAgentTools for AI agent integration
 * 3. Calling tools programmatically
 *
 * In a real AI agent app, you would:
 * 1. Convert AgentTool to your LLM framework's tool format
 * 2. Let the LLM decide which tool to call
 * 3. Execute the selected tool and feed results back to the LLM
 */
class MainActivity : ComponentActivity() {

    private val adbManager by lazy { AdbAgentManager.getInstance(this) }
    private val adbTools by lazy { AdbAgentTools(adbManager) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                DemoScreen(adbManager, adbTools)
            }
        }
    }
}

data class LogEntry(val timestamp: String, val message: String, val isError: Boolean = false)

@Composable
fun DemoScreen(manager: AdbAgentManager, tools: AdbAgentTools) {
    var logs by remember { mutableStateOf(listOf<LogEntry>()) }
    var connected by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun addLog(msg: String, isError: Boolean = false) {
        val ts = java.time.LocalTime.now().toString().substringBefore(".")
        logs = logs + LogEntry(ts, msg, isError)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("ADB Agent Connect Demo") },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                )
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Status
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = if (connected)
                            MaterialTheme.colorScheme.primaryContainer
                        else
                            MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            "Status: ${if (connected) "CONNECTED" else "DISCONNECTED"}",
                            style = MaterialTheme.typography.titleMedium
                        )
                        if (connected) {
                            val device = manager.getConnectedDevices().firstOrNull()
                            if (device != null) {
                                Text("Host: ${device.host}:${device.port}")
                            }
                        }
                    }
                }
            }

            // Quick actions
            item {
                Text("Quick Actions", style = MaterialTheme.typography.titleSmall)
            }

            // Auto Connect
            item {
                Button(
                    onClick = {
                        scope.launch {
                            addLog("Trying auto-connect...")
                            try {
                                val result = tools.autoConnectTool.execute.invoke(JsonObject(emptyMap()))
                                connected = result.success
                                addLog(result.data["message"] ?: result.data["error"] ?: "Done",
                                    isError = !result.success)
                            } catch (e: Exception) {
                                addLog("Error: ${e.message}", isError = true)
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !connected
                ) {
                    Text("Auto Connect (adb_auto_connect)")
                }
            }

            // Execute test command
            item {
                Button(
                    onClick = {
                        scope.launch {
                            if (!connected) {
                                addLog("Not connected!", isError = true)
                                return@launch
                            }
                            val cmd = "dumpsys battery"
                            addLog("Executing: $cmd")
                            val params = JsonObject(mapOf("command" to JsonPrimitive(cmd)))
                            val result = tools.executeTool.execute.invoke(params)
                            addLog(result.data["output"] ?: result.data["error"] ?: "Done")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = connected
                ) {
                    Text("Test: dumpsys battery (adb_execute)")
                }
            }

            // Execute ps command
            item {
                Button(
                    onClick = {
                        scope.launch {
                            if (!connected) {
                                addLog("Not connected!", isError = true)
                                return@launch
                            }
                            addLog("Executing: ps -A")
                            val params = JsonObject(mapOf("command" to JsonPrimitive("ps -A")))
                            val result = tools.executeTool.execute.invoke(params)
                            val output = result.data["output"] ?: ""
                            addLog("Processes found: ${output.lines().size}")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = connected
                ) {
                    Text("Test: ps -A (adb_execute)")
                }
            }

            // Disconnect
            item {
                OutlinedButton(
                    onClick = {
                        tools.disconnectTool.execute.invoke(JsonObject(emptyMap()))
                        connected = false
                        addLog("Disconnected")
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = connected
                ) {
                    Text("Disconnect")
                }
            }

            // Check status
            item {
                OutlinedButton(
                    onClick = {
                        val result = tools.listDevicesTool.execute.invoke(JsonObject(emptyMap()))
                        connected = result.data["connected"] == "true"
                        addLog(result.data["devices"] ?: "No devices")
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Check Connection (adb_list_devices)")
                }
            }

            // Log output
            item {
                Spacer(Modifier.height(8.dp))
                Text("Log", style = MaterialTheme.typography.titleSmall)
            }

            items(logs) { entry ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = if (entry.isError)
                        MaterialTheme.colorScheme.errorContainer
                    else
                        MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small
                ) {
                    Text(
                        text = "[${entry.timestamp}] ${entry.message}",
                        modifier = Modifier.padding(8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = if (entry.isError)
                            MaterialTheme.colorScheme.error
                        else
                            MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
