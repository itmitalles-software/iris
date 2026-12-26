package io.wutz.apollo.ui.mcp

import io.wutz.apollo.R
import io.wutz.apollo.data.model.AddMcpServerRequest
import io.wutz.apollo.data.model.McpServerTestResponse
import io.wutz.apollo.data.model.McpServerToolInfo
import io.wutz.apollo.ui.common.UiText
import io.wutz.apollo.util.SharedJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.Locale
import kotlin.math.ceil

/**
 * Client-side parser for MCP server JSON configs (Claude Desktop / Cursor formats, single server JSON).
 * Issue #1029.
 */
object McpJsonParser {
    private val json = SharedJson.lenient

    /**
     * Parses pasted JSON text into a list of [AddMcpServerRequest] models.
     * Returns an empty list if no valid server entries are found or if parsing fails.
     */
    fun parse(text: String): List<AddMcpServerRequest> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()

        val rootElement: JsonElement =
            try {
                json.parseToJsonElement(trimmed)
            } catch (_: Exception) {
                return emptyList()
            }

        if (rootElement !is JsonObject) return emptyList()

        // 1. Check for wrapped "mcpServers" or "mcp_servers" container
        val wrapper = rootElement["mcpServers"] ?: rootElement["mcp_servers"]
        if (wrapper is JsonObject) {
            return parseServerMap(wrapper)
        }

        // 2. Check if the root object itself is a single server definition (has "command" or "url" directly)
        if (isServerObject(rootElement)) {
            val name =
                (rootElement["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: inferName(rootElement)
            val req = parseSingleServer(name, rootElement)
            return if (req != null) listOf(req) else emptyList()
        }

        // 3. Check if the root object is a dictionary of name -> serverObject
        val mapEntries = parseServerMap(rootElement)
        if (mapEntries.isNotEmpty()) {
            return mapEntries
        }

        return emptyList()
    }

    private fun parseServerMap(obj: JsonObject): List<AddMcpServerRequest> {
        val results = mutableListOf<AddMcpServerRequest>()
        for ((name, element) in obj) {
            if (element is JsonObject && isServerObject(element)) {
                val req = parseSingleServer(name, element)
                if (req != null) {
                    results.add(req)
                }
            }
        }
        return results
    }

    private fun isServerObject(obj: JsonObject): Boolean =
        obj.containsKey("command") || obj.containsKey("url") || obj.containsKey("transport")

    private fun parseSingleServer(
        name: String,
        obj: JsonObject,
    ): AddMcpServerRequest? {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return null

        val url =
            (obj["url"] as? JsonPrimitive)
                ?.contentOrNull
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        val commandLine = commandLine(obj)
        val command = commandLine.firstOrNull()

        if (url == null && command == null) return null

        val listedArgs: List<String>? =
            when (val argsElement = obj["args"]) {
                is JsonArray -> {
                    argsElement.mapNotNull {
                        (it as? JsonPrimitive)?.contentOrNull
                    }
                }

                else -> {
                    null
                }
            }

        // Some clients put the arguments into the command list instead of (or in addition to) "args".
        val args = if (commandLine.size > 1) commandLine.drop(1) + listedArgs.orEmpty() else listedArgs

        val env: Map<String, String>? =
            when (val envElement = obj["env"]) {
                is JsonObject -> {
                    envElement.entries
                        .mapNotNull { (k, v) ->
                            (v as? JsonPrimitive)?.contentOrNull?.let { k to it }
                        }.toMap()
                        .takeIf { it.isNotEmpty() }
                }

                else -> {
                    null
                }
            }

        // Auth detection from "auth" or "headers"
        var auth = (obj["auth"] as? JsonPrimitive)?.contentOrNull?.lowercase()
        var bearerToken = (obj["bearerToken"] as? JsonPrimitive)?.contentOrNull

        val headers = obj["headers"]
        if (headers is JsonObject) {
            val authHeader =
                (headers["Authorization"] as? JsonPrimitive)?.contentOrNull
                    ?: (headers["authorization"] as? JsonPrimitive)?.contentOrNull
            if (authHeader != null) {
                auth = "header"
                if (authHeader.startsWith("Bearer ", ignoreCase = true)) {
                    bearerToken = authHeader.substring(7).trim()
                } else {
                    bearerToken = authHeader.trim()
                }
            }
        }

        val finalAuth =
            when (auth) {
                "oauth" -> "oauth"
                "header" -> "header"
                else -> "none"
            }

        return AddMcpServerRequest(
            name = cleanName,
            url = if (command == null) url else null,
            command = command,
            args = args,
            env = env,
            auth = finalAuth,
            bearerToken = if (finalAuth == "header") bearerToken else null,
        )
    }

    /** `command` as executable plus leading arguments; empty when it is missing or neither a string nor a string list. */
    private fun commandLine(obj: JsonObject): List<String> {
        val parts =
            when (val element = obj["command"]) {
                is JsonPrimitive -> listOf(element.contentOrNull)
                is JsonArray -> element.map { (it as? JsonPrimitive)?.contentOrNull }
                else -> emptyList()
            }
        val executable = parts.firstOrNull()?.trim()
        if (executable.isNullOrEmpty() || parts.any { it == null }) return emptyList()
        return listOf(executable) + parts.drop(1).filterNotNull()
    }

    private fun inferName(obj: JsonObject): String {
        val commandLine = commandLine(obj)
        val command = commandLine.firstOrNull()
        val args = obj["args"]
        if (!command.isNullOrEmpty()) {
            if (commandLine.size > 1 || (args is JsonArray && args.isNotEmpty())) {
                val firstArg =
                    commandLine.getOrNull(1)
                        ?: ((args as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull
                if (firstArg != null && !firstArg.startsWith("-")) {
                    return sanitizeName(firstArg.split("/").last())
                }
            }
            return sanitizeName(command.split("/").last())
        }
        val url = (obj["url"] as? JsonPrimitive)?.contentOrNull?.trim()
        if (!url.isNullOrEmpty()) {
            return try {
                val host = java.net.URI(url).host ?: "server"
                host.split(".").firstOrNull { it != "api" && it != "www" && it != "mcp" } ?: "server"
            } catch (_: Exception) {
                "server"
            }
        }
        return "server"
    }

    private fun sanitizeName(raw: String): String =
        raw
            .replace(Regex("""\.(cjs|js|mjs|py|ts)$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""^(mcp-server-|server-|mcp-)"""), "")
            .replace(Regex("""(-mcp-server|-mcp|-server)$"""), "")
            .ifEmpty { "server" }
}

/**
 * Token overhead estimator for MCP server tool schemas (issue #1029).
 */
object McpTokenEstimator {
    /**
     * Approximate token overhead for a server's tool schemas.
     * Sum of ceil(schema_chars / 4.0) over tools carrying valid schema_chars.
     */
    fun estimateTokens(tools: List<McpServerToolInfo>): Int? {
        var total = 0
        var sawValid = false
        for (tool in tools) {
            val chars = tool.schemaChars
            if (chars != null && chars > 0) {
                total += ceil(chars / 4.0).toInt()
                sawValid = true
            }
        }
        return if (sawValid) total else null
    }

    /** "N tools" or "N tools • ~1.2k tokens"; the token figure keeps its compact US formatting. */
    fun formatTokenOverhead(
        toolCount: Int,
        tokenEstimate: Int?,
    ): UiText {
        val toolStr = UiText.plural(R.plurals.mcp_msg_tool_count, toolCount)
        if (tokenEstimate == null) return toolStr
        val tokenFormatted =
            if (tokenEstimate >= 1000) {
                String.format(Locale.US, "%.1fk", tokenEstimate / 1000.0)
            } else {
                tokenEstimate.toString()
            }
        return UiText.res(R.string.mcp_msg_tool_token_overhead, toolStr, tokenFormatted)
    }
}

/**
 * Health status for visual color-coded badges (issue #1029).
 */
enum class McpHealthStatus {
    HEALTHY,
    AUTH_REQUIRED,
    ERROR,
    TESTING,
    UNKNOWN,
    ;

    companion object {
        fun resolve(
            isTesting: Boolean,
            testResult: McpServerTestResponse?,
            serverStatus: String?,
            serverError: String?,
        ): McpHealthStatus {
            if (isTesting) return TESTING
            if (testResult != null) {
                if (testResult.ok) return HEALTHY
                val err = (testResult.error ?: "").lowercase()
                if (err.contains("oauth") || err.contains("auth") || err.contains("token")) {
                    return AUTH_REQUIRED
                }
                return ERROR
            }
            if (!serverError.isNullOrBlank()) {
                val err = serverError.lowercase()
                if (err.contains("oauth") || err.contains("auth") || err.contains("token")) {
                    return AUTH_REQUIRED
                }
                return ERROR
            }
            if (serverStatus != null) {
                return when (serverStatus.lowercase()) {
                    "running", "ok", "connected", "healthy" -> HEALTHY
                    "error", "failed" -> ERROR
                    else -> UNKNOWN
                }
            }
            return UNKNOWN
        }
    }
}
