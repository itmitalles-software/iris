package io.wutz.apollo.data.ws

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
enum class PluginSettingFieldType {
    @SerialName("string")
    STRING,

    @SerialName("number")
    NUMBER,

    @SerialName("boolean")
    BOOLEAN,

    @SerialName("enum")
    ENUM,

    @SerialName("secret")
    SECRET,

    @SerialName("json")
    JSON,

    /** A type this app does not know: shown read-only and never saved. */
    UNKNOWN,
}

@Serializable
data class PluginSettingField(
    val key: String,
    val type: PluginSettingFieldType = PluginSettingFieldType.UNKNOWN,
    val label: String,
    val description: String = "",
    val required: Boolean = false,
    val value: JsonElement? = null,
    val default: JsonElement? = null,
    val choices: List<String>? = null,
    val env: String? = null,
    @SerialName("has_value") val hasValue: Boolean? = null,
)

@Serializable
enum class PluginServerState {
    @SerialName("connected")
    CONNECTED,

    @SerialName("app_not_running")
    APP_NOT_RUNNING,

    @SerialName("hermes_not_connected")
    HERMES_NOT_CONNECTED,

    @SerialName("endpoint_unavailable")
    ENDPOINT_UNAVAILABLE,

    @SerialName("no_interactive_session")
    NO_INTERACTIVE_SESSION,

    @SerialName("version_too_old")
    VERSION_TOO_OLD,

    @SerialName("missing_app")
    MISSING_APP,

    @SerialName("unsupported_gpu")
    UNSUPPORTED_GPU,

    @SerialName("unknown")
    UNKNOWN,
}

@Serializable
data class PluginServerRow(
    val name: String,
    val state: PluginServerState = PluginServerState.UNKNOWN,
    val sentence: String = "",
)

@Serializable
data class AgentPluginRow(
    val name: String,
    val key: String? = null,
    val version: String = "",
    val description: String = "",
    val source: String = "",
    val status: String = "",
    val portable: Boolean = false,
    @SerialName("install_dir") val installDir: String = "",
    @SerialName("has_desktop_half") val hasDesktopHalf: Boolean = false,
    val servers: List<PluginServerRow> = emptyList(),
    @SerialName("settings_schema") val settingsSchema: List<PluginSettingField>? = null,
    @SerialName("catalog_name") val catalogName: String? = null,
    @SerialName("catalog_tier") val catalogTier: String? = null,
    @SerialName("installed_sha") val installedSha: String? = null,
    @SerialName("catalog_sha") val catalogSha: String? = null,
    @SerialName("catalog_version") val catalogVersion: String? = null,
    @SerialName("update_available") val updateAvailable: Boolean? = null,
    @SerialName("pinned_sha") val pinnedSha: String? = null,
)

@Serializable
data class PluginsManageSettingsResult(
    val ok: Boolean = false,
    val name: String? = null,
    val written: List<String>? = null,
    val plugin: AgentPluginRow? = null,
    val error: String? = null,
)
