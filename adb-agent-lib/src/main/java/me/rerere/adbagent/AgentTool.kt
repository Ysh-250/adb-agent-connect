package me.rerere.adbagent

import kotlinx.serialization.json.JsonObject

/**
 * Framework-agnostic tool definition for AI agent integration.
 *
 * This is a simplified tool type that can be adapted to any AI framework
 * (LangChain, Semantic Kernel, custom LLM pipelines, etc.).
 *
 * Each tool has:
 * - A unique name used for tool calling
 * - A description that guides the LLM on when and how to use it
 * - A parameter schema describing expected inputs
 * - An execute function that takes JSON parameters and returns JSON results
 */
data class AgentTool(
    val name: String,
    val description: String,
    val parameters: Map<String, ParameterDef>,
    val requiredParams: List<String>,
    val execute: suspend (JsonObject) -> AgentToolResult
)

/**
 * Parameter definition for a tool.
 */
data class ParameterDef(
    val type: String = "string",
    val description: String = "",
    val required: Boolean = false,
    val defaultValue: String? = null,
    val enumValues: List<String>? = null
)

/**
 * Result of executing a tool.
 */
data class AgentToolResult(
    val success: Boolean,
    val data: Map<String, String>
)
