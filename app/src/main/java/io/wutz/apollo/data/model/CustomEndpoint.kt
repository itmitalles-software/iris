package io.wutz.apollo.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * One custom OpenAI-compatible endpoint returned by `GET /api/providers/custom-endpoints`.
 *
 * Wire schema (hermes_cli/web_routers/config_env.py `_endpoint_row`): id, name, base_url, model, models,
 * api_mode, context_length, discover_models, has_api_key, api_key_preview, is_current, source.
 *
 * The server's `api_key_preview` is deliberately not modelled: the app only needs to know whether a key is
 * set ([hasApiKey]) and never reads, keeps or shows any part of it.
 */
@Serializable
data class CustomEndpoint(
    val id: String,
    val name: String = "",
    @SerialName("base_url") val baseUrl: String = "",
    val model: String = "",
    val models: List<String> = emptyList(),
    @SerialName("api_mode") val apiMode: String = "",
    @SerialName("context_length")
    @Serializable(with = LenientStringSerializer::class)
    val contextLength: String? = null,
    @SerialName("discover_models") val discoverModels: Boolean = true,
    @SerialName("has_api_key") val hasApiKey: Boolean = false,
    @SerialName("is_current") val isCurrent: Boolean = false,
    val source: String = "",
) {
    /** The name to show: the display name, or the id when the server sent none. */
    val displayName: String get() = name.ifBlank { id }

    /**
     * True when saving [other] as a new endpoint would hit this one: the server keys endpoints by the slug of the
     * name (letters, digits, `_` and `-`, lowercased) and overwrites an existing endpoint with the same slug.
     */
    fun hasSameNameAs(other: String): Boolean {
        if (other.isBlank()) return false
        val wanted = customEndpointSlug(other)
        return customEndpointSlug(id) == wanted || customEndpointSlug(displayName) == wanted
    }
}

private val SlugRun = Regex("[^A-Za-z0-9_-]+")

/** Mirrors the server's endpoint id: runs of other characters become `-`, edges are trimmed, lowercased, else `custom`. */
internal fun customEndpointSlug(name: String): String =
    name
        .trim()
        .replace(SlugRun, "-")
        .trim('-', '_')
        .lowercase()
        .ifEmpty { "custom" }

/** The main model slot of the config, returned next to the endpoint list. */
@Serializable
data class CustomEndpointCurrent(
    val provider: String = "",
    val model: String = "",
    @SerialName("base_url") val baseUrl: String = "",
)

/**
 * `GET /api/providers/custom-endpoints`; `DELETE /{id}` and `POST` (upsert) answer with the same shape plus
 * `ok` (and `id` on upsert).
 */
@Serializable
data class CustomEndpointsResponse(
    val endpoints: List<CustomEndpoint> = emptyList(),
    val current: CustomEndpointCurrent = CustomEndpointCurrent(),
    val ok: Boolean? = null,
    val id: String? = null,
)

/** One `/v1/models` row with the routing metadata a gateway may advertise on a reasoning alias. */
@Serializable
data class CustomEndpointModelDetail(
    val id: String,
    @SerialName("canonical_model") val canonicalModel: String? = null,
    @SerialName("reasoning_effort") val reasoningEffort: String? = null,
)

/**
 * Body of `POST /api/providers/custom-endpoints` (save) and `POST .../validate` (probe).
 *
 * [apiKey] is sent only for the one request that needs it and is never kept in a state holder: this class
 * is built right before the call and dropped after it. `null` leaves a stored key alone; a blank string
 * would clear it, which the app never sends. [toString] hides the key so that logging a request cannot leak it.
 */
@Serializable
data class CustomEndpointRequest(
    val name: String,
    @SerialName("base_url") val baseUrl: String,
    val model: String,
    @SerialName("api_key") val apiKey: String? = null,
    val models: List<String>? = null,
    @SerialName("model_details") val modelDetails: List<CustomEndpointModelDetail>? = null,
    @SerialName("make_default") val makeDefault: Boolean = false,
) {
    override fun toString(): String =
        "CustomEndpointRequest(name=$name, baseUrl=$baseUrl, model=$model, apiKey=${if (apiKey == null) "none" else "***"})"
}

/** `POST /api/providers/custom-endpoints/validate`: the probe never fails the HTTP call, it reports in the body. */
@Serializable
data class CustomEndpointValidation(
    val ok: Boolean = false,
    val reachable: Boolean = true,
    val message: String = "",
    val models: List<String> = emptyList(),
    @SerialName("model_details") val modelDetails: List<CustomEndpointModelDetail> = emptyList(),
    @SerialName("transport_checked") val transportChecked: String? = null,
    @SerialName("resolved_base_url") val resolvedBaseUrl: String? = null,
)

/** `POST /api/providers/custom-endpoints/{id}/activate` */
@Serializable
data class CustomEndpointActivateResponse(
    val ok: Boolean = false,
    val provider: String = "",
    val model: String = "",
)
