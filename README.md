# ADB Agent Connect

[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-8.0%2B-green.svg)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.3.21-purple.svg)](https://kotlinlang.org)

> **Let your AI agent connect to the phone by itself via Wireless Debugging.**

ADB Agent Connect is an Android library that gives AI agents the power to autonomously establish Wireless ADB connections. The user only needs to tell the AI the pairing information — the AI handles everything else using tools.

Built on battle-tested code from the [RikkaHub](https://github.com/rerere/rikkahub) and [PokeClaw](https://github.com/rerere/pokeclaw) mobile AI agent apps.

---

## 🎯 What Problem This Solves

Traditional approach: User copies pairing code → User types ADB commands manually → User manages connections. **This breaks the AI agent experience.**

With ADB Agent Connect: **User tells AI → AI uses tools to connect → AI uses tools to execute commands.**

```
User: "Here's my pairing code: 123456, port 45451"
  ↓
AI:  adb_pair_and_connect("127.0.0.1", 45451, "123456")  ✅ Connected!
  ↓
AI:  adb_execute("dumpsys battery")  →  level: 85, plugged: AC
  ↓
AI:  "Your battery is at 85% and charging. Need anything else?"
```

---

## 🏗 Architecture

```
┌─────────────────────────────────────┐
│         AI Agent (LLM)              │
│  Decides which tool to call         │
└─────────────┬───────────────────────┘
              │ Tool calling
┌─────────────▼───────────────────────┐
│      AdbAgentTools (this lib)       │
│  ┌─────────────────────────────┐    │
│  │ adb_auto_connect            │    │  ← Auto-connect via mDNS
│  │ adb_pair_and_connect        │    │  ← SPAKE2 pairing + connect
│  │ adb_execute                 │    │  ← Shell command execution
│  │ adb_list_devices            │    │  ← Connection status
│  │ adb_disconnect              │    │  ← Cleanup
│  └──────────────┬──────────────┘    │
└─────────────────┼───────────────────┘
                  │
┌─────────────────▼───────────────────┐
│       AdbAgentManager               │
│  - RSA 2048 key pair management     │
│  - mDNS service discovery           │
│  - SPAKE2 pairing protocol          │
│  - Persistent shell stream          │
│    (background reader + polling)    │
└─────────────────┬───────────────────┘
                  │
┌─────────────────▼───────────────────┐
│    libadb (ADB protocol library)    │
│  - TCP/TLS connection               │
│  - RSA authentication               │
│  - Stream multiplexing              │
│  - SPAKE2 pairing context           │
└─────────────────────────────────────┘
```

### Key Design Decisions

| Decision | Why |
|----------|-----|
| **Persistent shell stream** | Never open new stream per command — avoids permanent `read()` blocking |
| **200ms + 500ms polling heuristic** | Detects command completion without relying on shell prompts or exit codes |
| **Multi-strategy auto-connect** | Tries localhost:5555 → mDNS → WiFi IP scan, maximizing success rate |
| **RSA key pair persistence** | Keys survive app restarts, no need to re-pair |

---

## 📦 Installation

### 1. Add the library to your project

**settings.gradle.kts:**
```kotlin
include(":adb-agent-lib")
include(":libadb")
// Copy these modules to your project, or use a Git submodule
```

**app/build.gradle.kts:**
```kotlin
dependencies {
    implementation(project(":adb-agent-lib"))
}
```

### 2. Required dependencies

The library transitively depends on:
- **libadb-android** (ADB protocol implementation, included as `:libadb` module)
- **BouncyCastle** (RSA key + X.509 certificate generation)
- **SPAKE2** (Wireless Debugging pairing protocol)
- **Conscrypt** (TLS 1.3 compatibility, especially for Xiaomi/HyperOS)

All included automatically via Gradle dependency resolution.

---

## 🚀 Quick Start

### 3-line integration

```kotlin
// 1. Get the singleton manager
val manager = AdbAgentManager.getInstance(context)

// 2. Create the AI tools
val tools = AdbAgentTools(manager)

// 3. Give tools to your AI agent
yourAiAgent.registerTools(tools.getTools())
```

### Full example

```kotlin
class MyActivity : ComponentActivity() {
    private val adbManager by lazy { AdbAgentManager.getInstance(this) }
    private val adbTools by lazy { AdbAgentTools(adbManager) }

    // In your AI agent framework:
    fun setupAiAgent() {
        // Convert AgentTool to your framework's format
        val tools = adbTools.getTools().map { tool ->
            YourFrameworkTool(
                name = tool.name,
                description = tool.description,
                parameters = tool.parameters,
                handler = { jsonParams ->
                    val result = runBlocking { tool.execute(jsonParams) }
                    mapOf("success" to result.success.toString()) + result.data
                }
            )
        }
        // Register with your LLM pipeline
        llmAgent.registerTools(tools)
    }
}
```

See the [example module](example/) for a complete runnable demo.

---

## 🛠 Available AI Tools

### `adb_auto_connect`
Auto-connect to the local ADB daemon (no pairing info needed).

**Strategy:**
1. Direct `localhost:5555` connection
2. mDNS service discovery (Android 11+)
3. WiFi IP scan with common ports (5555, 5554)

**When to use:** First attempt — always try this before asking user for pairing info.

---

### `adb_pair_and_connect`
One-step pairing + connection (recommended for first-time setup).

**Parameters:**
| Param | Type | Required | Description |
|-------|------|----------|-------------|
| `host` | string | No | IP address (default `127.0.0.1`) |
| `pairing_port` | integer | **Yes** | Port from "Pair with pairing code" dialog |
| `pairing_code` | string | **Yes** | 6-digit code (expires 30-60 seconds) |

**User gets these values from:**
Settings → Developer Options → Wireless Debugging → "Pair with pairing code"

---

### `adb_execute`
Execute any shell command with system-level access.

**Parameters:**
| Param | Type | Required | Description |
|-------|------|----------|-------------|
| `command` | string | **Yes** | Shell command to execute |
| `timeout` | integer | No | Timeout in ms (default 10000, max 30000) |

**Supported operations:**
- 📁 File operations: `ls`, `cat`, `rm`, `mv`, `cp`, `chmod`, `find`, `grep`
- 📦 App management: `pm list packages`, `pm install`, `pm uninstall`, `pm grant`
- 🔍 System queries: `dumpsys`, `getprop`, `settings`, `content`
- 🌐 Network: `ping`, `ifconfig`, `netstat`
- ⚙️ Process management: `ps`, `kill`, `top`
- 🖱️ UI simulation: `input keyevent`, `input tap`, `input swipe`

---

### `adb_list_devices`
Check which devices are connected and their states.

---

### `adb_disconnect`
Gracefully disconnect from the current ADB device.

---

## 🔧 How the Shell Execution Works

This is the key innovation that prevents the infamous "ADB command hangs forever" bug.

### Problem
Opening a new `shell` stream per command and calling `stream.read()` can **block indefinitely** because there's no reliable EOF signal from the shell.

### Solution: Persistent Shell Stream + Polling

```
┌──────────────────────────────────────┐
│  Persistent Shell Stream              │
│  (openStream(LocalServices.SHELL))    │
│                                       │
│  ┌──────────────────────────────┐     │
│  │  Background Daemon Thread    │     │
│  │  while(true):                │     │
│  │    bytes = stream.read()     │ ◄──┐│
│  │    buffer.append(bytes)      │    ││
│  └──────────────────────────────┘    ││
│                                       ││
│  Command Execution:                   ││
│  1. Clear buffer                      ││
│  2. Write "command\n" to stream       ││
│  3. Poll for stability:               ││
│     delay(200) → read buffer ─────────┘│
│     delay(500) → read buffer           │
│     if (unchanged && non-empty) → DONE │
│                                         │
│     timeout → return partial output     │
└──────────────────────────────────────┘
```

The `200ms + 500ms` heuristic is battle-tested: commands produce output in bursts, and when output hasn't changed for 500ms, the command is almost certainly done.

---

## 🧪 Testing

```bash
# Build everything
./gradlew assembleDebug

# Run tests
./gradlew test

# Install the example app
./gradlew :example:installDebug
```

---

## 🤝 Framework Integration

`AgentTool` is framework-agnostic by design. To use with your AI framework:

### LangChain4j
```kotlin
val langchainTools = adbTools.getTools().map { it.toLangChainTool() }
```

### Semantic Kernel
```kotlin
val skFunctions = adbTools.getTools().map { it.toSKFunction() }
```

### Custom
```kotlin
// Convert to your own format
data class MyTool(
    val name: String,
    val description: String,
    val schema: JsonSchema,
    val handler: (JsonObject) -> JsonObject
)

fun AgentTool.toMyTool() = MyTool(
    name = name,
    description = description,
    schema = buildJsonSchema(parameters),
    handler = { params -> 
        runBlocking { execute(params) }.let { 
            buildJsonObject { /* ... */ } 
        }
    }
)
```

---

## 📊 Projects Using This Library

| Project | Description |
|---------|-------------|
| [RikkaHub](https://github.com/rerere/rikkahub) | Full-featured mobile AI agent with 30+ tools |
| [PokeClaw](https://github.com/rerere/pokeclaw) | Specialized mobile AI agent |

> **Note:** This library was extracted from RikkaHub — the code is the same proven implementation used in production.

---

## 🙏 Credits

- **libadb-android** by [MuntashirAkon](https://github.com/MuntashirAkon/libadb-android) — The ADB protocol implementation that makes this possible
- **SPAKE2** by the same author — SPAKE2 Java implementation for ADB pairing
- **BouncyCastle** — Cryptographic library for RSA key management
- **PokeClaw** — Reference implementation of the persistent shell stream pattern
- **RikkaHub** — Original implementation of the AI-accessible ADB tools

---

## 📄 License

```
Copyright 2026 RikkaHub Contributors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
```

> **Note:** The `libadb` module includes code from [libadb-android](https://github.com/MuntashirAkon/libadb-android), which is dual-licensed under GPL-3.0-or-later OR Apache-2.0.
