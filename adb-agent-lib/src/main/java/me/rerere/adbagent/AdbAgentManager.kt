package me.rerere.adbagent

import android.content.Context
import android.os.Build
import android.util.Log
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbPairingRequiredException
import io.github.muntashirakon.adb.AdbStream
import io.github.muntashirakon.adb.LocalServices
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.OutputStream
import java.security.PrivateKey
import java.security.cert.Certificate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Concrete ADB connection manager implementation.
 *
 * Core features:
 * - RSA 2048 key pair generation with persistent storage
 * - mDNS-based auto-discovery (Android 11+)
 * - SPAKE2 pairing protocol for Wireless Debugging
 * - Persistent shell stream with background reader + polling for reliable command execution
 *
 * This is a singleton-per-Context; use [getInstance] to obtain.
 *
 * ## How it works
 *
 * ### Connection flow
 * 1. **Auto-connect**: Try localhost:5555 → mDNS discovery → WiFi IP scan
 * 2. **Pair + connect**: SPAKE2 pairing → auto-connect strategies
 *
 * ### Shell execution
 * Instead of opening a new stream per command (which can block forever on read()),
 * we maintain a persistent shell stream with a background daemon thread that
 * continuously reads output into a buffer. The polling heuristic (200ms + 500ms
 * stability check) detects command completion without timeout races.
 *
 * This design is battle-tested in the PokeClaw and RikkaHub AI agent projects.
 */
class AdbAgentManager private constructor(private val context: Context) :
    AbsAdbConnectionManager(), AdbConnectionManager {

    companion object {
        private const val TAG = "AdbAgentManager"
        private const val PRIVATE_KEY_FILE = "adb_agent_private.key"
        private const val CERT_FILE = "adb_agent_cert.pem"

        @Volatile
        private var instance: AdbAgentManager? = null

        /**
         * Get or create the singleton instance.
         * @param context Application context (automatically uses applicationContext)
         */
        @JvmStatic
        fun getInstance(context: Context): AdbAgentManager {
            return instance ?: synchronized(this) {
                instance ?: AdbAgentManager(context.applicationContext).also { instance = it }
            }
        }
    }

    // ===================== Key Pair =====================
    private var privateKey: PrivateKey? = null
    private var certificate: Certificate? = null

    // ===================== Connection State =====================
    private val connecting = AtomicBoolean(false)
    private var connectionState: ConnectionState = ConnectionState.DISCONNECTED
    private var currentHost: String = ""
    private var currentPort: Int = 0

    // ===================== Persistent Shell Stream =====================
    private var shellStream: AdbStream? = null
    private val shellOutputLock = Any()
    private val shellOutputBuffer = StringBuilder()
    private var shellReaderThread: Thread? = null

    init {
        setApi(Build.VERSION.SDK_INT)
        ensureKeyPair()
    }

    // ===================== KeyPair Lifecycle =====================

    private fun ensureKeyPair() {
        val filesDir = context.filesDir
        val privateKeyFile = java.io.File(filesDir, PRIVATE_KEY_FILE)
        val certFile = java.io.File(filesDir, CERT_FILE)

        if (privateKeyFile.exists() && certFile.exists()) {
            try {
                privateKey = readPrivateKey(privateKeyFile)
                certificate = readCertificate(certFile)
                if (privateKey != null && certificate != null) {
                    Log.i(TAG, "Loaded existing ADB key pair")
                    return
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to load existing key pair, regenerating", e)
            }
        }

        try {
            generateAndSaveKeyPair(filesDir)
            Log.i(TAG, "Generated new ADB key pair")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to generate ADB key pair", e)
        }
    }

    private fun generateAndSaveKeyPair(filesDir: java.io.File) {
        // Generate RSA 2048 key pair
        val keyPairGenerator = java.security.KeyPairGenerator.getInstance("RSA")
        keyPairGenerator.initialize(2048, java.security.SecureRandom())
        val keyPair = keyPairGenerator.generateKeyPair()

        privateKey = keyPair.private
        val publicKey = keyPair.public

        // Create self-signed X.509 certificate (valid 1 year)
        val subject = org.bouncycastle.asn1.x500.X500Name("CN=ADB Agent Connect")
        val serial = java.math.BigInteger.valueOf(System.currentTimeMillis())
        val notBefore = java.util.Date()
        val notAfter = java.util.Date(System.currentTimeMillis() + 365L * 24 * 60 * 60 * 1000)

        val bcProvider = org.bouncycastle.jce.provider.BouncyCastleProvider()
        val certBuilder = org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder(
            subject, serial, notBefore, notAfter, subject, publicKey
        )
        val signer = org.bouncycastle.operator.jcajce.JcaContentSignerBuilder("SHA256withRSA")
            .setProvider(bcProvider)
            .build(privateKey)
        certificate = org.bouncycastle.cert.jcajce.JcaX509CertificateConverter()
            .setProvider(bcProvider)
            .getCertificate(certBuilder.build(signer))

        // Persist to files
        java.io.FileOutputStream(java.io.File(filesDir, PRIVATE_KEY_FILE)).use {
            it.write(privateKey!!.encoded)
        }
        java.io.FileOutputStream(java.io.File(filesDir, CERT_FILE)).use {
            it.write(certificate!!.encoded)
        }
    }

    private fun readPrivateKey(file: java.io.File): PrivateKey? {
        if (!file.exists()) return null
        val bytes = file.readBytes()
        val keyFactory = java.security.KeyFactory.getInstance("RSA")
        return keyFactory.generatePrivate(java.security.spec.PKCS8EncodedKeySpec(bytes))
    }

    private fun readCertificate(file: java.io.File): Certificate? {
        if (!file.exists()) return null
        java.io.FileInputStream(file).use {
            return java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(it)
        }
    }

    // ===================== AbsAdbConnectionManager Overrides =====================

    override fun getPrivateKey(): PrivateKey {
        return privateKey ?: throw IllegalStateException("ADB key pair not initialized")
    }

    override fun getCertificate(): Certificate {
        return certificate ?: throw IllegalStateException("ADB key pair not initialized")
    }

    override fun getDeviceName(): String = "ADB-Agent-Connect"

    // ===================== Connection =====================

    override suspend fun connectToDevice(host: String, port: Int): Boolean = withContext(Dispatchers.IO) {
        try {
            if (isConnected) return@withContext true

            connectionState = ConnectionState.CONNECTING
            currentHost = host
            currentPort = port

            closeShellStream()

            Log.i(TAG, "Connecting to $host:$port...")
            setHostAddress(host)
            val connected = connect(host, port)
            if (connected) {
                connectionState = ConnectionState.CONNECTED
                Log.i(TAG, "Connected to $host:$port")
                true
            } else {
                connectionState = ConnectionState.ERROR
                Log.e(TAG, "Failed to connect to $host:$port")
                false
            }
        } catch (e: Exception) {
            connectionState = ConnectionState.ERROR
            Log.e(TAG, "Connection failed to $host:$port", e)
            false
        }
    }

    override suspend fun autoConnectLocal(): Boolean = withContext(Dispatchers.IO) {
        if (connecting.get()) return@withContext false
        if (isConnected) return@withContext true

        connecting.set(true)
        try {
            closeShellStream()

            // Strategy 1: localhost:5555
            try {
                Log.i(TAG, "Trying localhost:5555...")
                setHostAddress("127.0.0.1")
                if (connect("127.0.0.1", 5555)) {
                    connectionState = ConnectionState.CONNECTED
                    currentHost = "127.0.0.1"
                    currentPort = 5555
                    Log.i(TAG, "Connected to localhost:5555")
                    return@withContext true
                }
            } catch (e: Exception) {
                Log.w(TAG, "localhost:5555 failed", e)
            }

            // Strategy 2: mDNS auto-discovery (Android 11+)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    Log.i(TAG, "Trying mDNS auto-discovery...")
                    val connected = autoConnect(context, 5000)
                    if (connected) {
                        connectionState = ConnectionState.CONNECTED
                        Log.i(TAG, "Connected via mDNS")
                        return@withContext true
                    }
                } catch (e: AdbPairingRequiredException) {
                    Log.w(TAG, "ADB pairing required - device not paired yet")
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "mDNS auto-connect failed", e)
                }
            }

            // Strategy 3: WiFi IP with common ports
            val host = getHostIpAddress()
            if (host != null && host != "127.0.0.1") {
                for (port in listOf(5555, 5554)) {
                    try {
                        Log.i(TAG, "Trying $host:$port...")
                        setHostAddress(host)
                        if (connect(host, port)) {
                            connectionState = ConnectionState.CONNECTED
                            currentHost = host
                            currentPort = port
                            Log.i(TAG, "Connected to $host:$port")
                            return@withContext true
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "$host:$port failed", e)
                    }
                }
            }

            Log.e(TAG, "All auto-connect attempts failed")
            connectionState = ConnectionState.ERROR
            return@withContext false
        } catch (e: Exception) {
            connectionState = ConnectionState.ERROR
            Log.e(TAG, "Auto-connect failed", e)
            return@withContext false
        } finally {
            connecting.set(false)
        }
    }

    override suspend fun pairAndConnect(
        host: String,
        pairingPort: Int,
        pairingCode: String
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            Log.i(TAG, "Starting pair and connect process...")
            Log.i(TAG, "Host: $host, Pairing port: $pairingPort")

            closeShellStream()

            // Step 1: Pair
            Log.i(TAG, "Step 1: Pairing with $host:$pairingPort...")
            setHostAddress(host)
            val pairSuccess = try {
                pair(host, pairingPort, pairingCode)
            } catch (e: Exception) {
                Log.e(TAG, "Pairing failed with exception", e)
                false
            }

            if (!pairSuccess) {
                Log.e(TAG, "Pairing failed")
                return@withContext false
            }
            Log.i(TAG, "Pairing successful!")

            // Step 2: Connect (try multiple strategies)
            Log.i(TAG, "Step 2: Auto-connecting after pairing...")

            // Try localhost:5555 first
            try {
                setHostAddress("127.0.0.1")
                if (connect("127.0.0.1", 5555)) {
                    connectionState = ConnectionState.CONNECTED
                    currentHost = "127.0.0.1"
                    currentPort = 5555
                    Log.i(TAG, "Connected to localhost:5555")
                    return@withContext true
                }
            } catch (e: Exception) {
                Log.w(TAG, "localhost:5555 failed", e)
            }

            // Try mDNS
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    val connected = autoConnect(context, 5000)
                    if (connected) {
                        connectionState = ConnectionState.CONNECTED
                        Log.i(TAG, "Connected via mDNS")
                        return@withContext true
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "mDNS auto-connect failed", e)
                }
            }

            // Try WiFi IP
            val wifiHost = getHostIpAddress()
            if (wifiHost != null && wifiHost != "127.0.0.1") {
                for (port in listOf(5555, 5554)) {
                    try {
                        setHostAddress(wifiHost)
                        if (connect(wifiHost, port)) {
                            connectionState = ConnectionState.CONNECTED
                            currentHost = wifiHost
                            currentPort = port
                            Log.i(TAG, "Connected to $wifiHost:$port")
                            return@withContext true
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "$wifiHost:$port failed", e)
                    }
                }
            }

            Log.e(TAG, "All connection attempts failed after pairing")
            false
        } catch (e: Exception) {
            Log.e(TAG, "Pair and connect failed", e)
            false
        }
    }

    override suspend fun pairDevice(host: String, port: Int, pairingCode: String): Boolean =
        withContext(Dispatchers.IO) {
            try {
                Log.i(TAG, "Pairing with $host:$port...")
                setHostAddress(host)
                val paired = pair(host, port, pairingCode)
                if (paired) {
                    Log.i(TAG, "Paired successfully with $host:$port")
                    true
                } else {
                    Log.e(TAG, "Failed to pair with $host:$port")
                    false
                }
            } catch (e: Exception) {
                Log.e(TAG, "Pairing failed with $host:$port", e)
                false
            }
        }

    override fun disconnectDevice() {
        try {
            closeShellStream()
            disconnect()
            connectionState = ConnectionState.DISCONNECTED
            Log.i(TAG, "Disconnected from ADB device")
        } catch (e: Exception) {
            Log.e(TAG, "Error disconnecting", e)
        }
    }

    override fun isDeviceConnected(): Boolean {
        return connectionState == ConnectionState.CONNECTED && isConnected
    }

    override fun getConnectedDevices(): List<AdbDeviceInfo> {
        if (!isDeviceConnected()) return emptyList()
        return listOf(
            AdbDeviceInfo(
                host = currentHost,
                port = currentPort,
                state = connectionState
            )
        )
    }

    // ===================== Shell Execution =====================

    /**
     * Execute a shell command via the persistent shell stream.
     *
     * Uses a polling-based stability heuristic (200ms + 500ms) to detect
     * command completion, avoiding the permanent-block issues of per-command
     * stream read() calls.
     */
    override suspend fun executeCommand(command: String, timeoutMs: Long): AdbCommandResult {
        return withContext(Dispatchers.IO) {
            if (!isDeviceConnected()) {
                return@withContext AdbCommandResult(
                    exitCode = -1, output = "",
                    error = "ADB not connected. Connect first using autoConnect or pairAndConnect."
                )
            }

            // Ensure persistent shell stream exists
            try {
                if (shellStream == null || shellStream!!.isClosed) {
                    prepareShellStream()
                }
            } catch (e: Exception) {
                return@withContext AdbCommandResult(
                    exitCode = -1, output = "",
                    error = "Failed to open shell stream: ${e.message}"
                )
            }

            val stream = shellStream
                ?: return@withContext AdbCommandResult(
                    exitCode = -1, output = "",
                    error = "Shell stream unavailable"
                )

            // Clear previous output
            synchronized(shellOutputLock) { shellOutputBuffer.setLength(0) }

            // Send command
            try {
                stream.openOutputStream().use { os: OutputStream ->
                    os.write("$command\n".toByteArray(Charsets.UTF_8))
                    os.flush()
                }
            } catch (e: Exception) {
                return@withContext AdbCommandResult(
                    exitCode = -1, output = "",
                    error = "Failed to send command: ${e.message}"
                )
            }

            // Poll for stable output
            pollShellOutput(timeoutMs, command)
        }
    }

    /**
     * Poll the shell output buffer until stable or timeout.
     *
     * Heuristic: if output doesn't change for 500ms and is non-empty,
     * the command is considered complete.
     */
    private suspend fun pollShellOutput(timeoutMs: Long, command: String): AdbCommandResult {
        return try {
            withTimeout(timeoutMs) {
                while (true) {
                    delay(200) // Initial wait
                    val current: String = synchronized(shellOutputLock) {
                        shellOutputBuffer.toString()
                    }
                    delay(500) // Stability wait
                    val later: String = synchronized(shellOutputLock) {
                        shellOutputBuffer.toString()
                    }
                    if (current == later && current.isNotEmpty()) {
                        return@withTimeout AdbCommandResult(
                            exitCode = 0,
                            output = current.trim(),
                            error = ""
                        )
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                AdbCommandResult(exitCode = -1, output = "", error = "")
            }
        } catch (e: TimeoutCancellationException) {
            val partial: String = synchronized(shellOutputLock) {
                shellOutputBuffer.toString().trim()
            }
            if (partial.isNotEmpty()) {
                AdbCommandResult(
                    exitCode = 0,
                    output = partial,
                    error = "Command completed but polling timed out after ${timeoutMs}ms"
                )
            } else {
                AdbCommandResult(
                    exitCode = -1, output = "",
                    error = "Command timed out after ${timeoutMs}ms with no output"
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Shell execution failed: $command", e)
            closeShellStream() // Clean up damaged stream
            AdbCommandResult(
                exitCode = -1, output = "",
                error = e.message ?: "Shell execution failed"
            )
        }
    }

    /**
     * Open a persistent shell stream and start a background daemon thread
     * that continuously reads output into [shellOutputBuffer].
     */
    private fun prepareShellStream() {
        closeShellStream()
        Log.i(TAG, "Opening persistent shell stream...")
        shellStream = openStream(LocalServices.SHELL)

        shellReaderThread = Thread({
            val buffer = ByteArray(4096)
            try {
                val stream = shellStream ?: return@Thread
                while (!Thread.currentThread().isInterrupted) {
                    val bytesRead = stream.read(buffer, 0, buffer.size)
                    if (bytesRead == -1) break
                    synchronized(shellOutputLock) {
                        shellOutputBuffer.append(String(buffer, 0, bytesRead))
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "Shell reader thread ended: ${e.message}")
            }
        }, "ADB-Shell-Reader").apply {
            isDaemon = true
            start()
        }
        Log.i(TAG, "Persistent shell stream ready")
    }

    private fun closeShellStream() {
        shellReaderThread?.interrupt()
        shellReaderThread = null
        try { shellStream?.close() } catch (_: Exception) {}
        shellStream = null
        synchronized(shellOutputLock) { shellOutputBuffer.setLength(0) }
    }

    // ===================== Utility =====================

    /**
     * Get the device's WiFi (non-loopback, IPv4) IP address.
     */
    private fun getHostIpAddress(): String? {
        try {
            val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val networkInterface = interfaces.nextElement()
                if (networkInterface.isLoopback || !networkInterface.isUp) continue
                val addresses = networkInterface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val address = addresses.nextElement()
                    if (address is java.net.Inet4Address && !address.isLoopbackAddress) {
                        return address.hostAddress
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get host IP address", e)
        }
        return null
    }
}
