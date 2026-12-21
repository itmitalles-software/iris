package io.wutz.apollo.util

import kotlinx.serialization.json.Json

/**
 * Shared, immutable [Json] instances for parsing gateway and local payloads. `Json` is thread-safe, so one instance per
 * configuration replaces the identical builders that used to be repeated in parsers, repositories and ViewModels.
 *
 * Only configurations used by several call sites live here. Callers with a different configuration (snake-case naming,
 * `encodeDefaults`, pretty printing, ...) keep their own instance on purpose.
 */
object SharedJson {
    /** Skips unknown keys; strict about everything else. */
    val ignoreUnknownKeys: Json = Json { ignoreUnknownKeys = true }

    /** Skips unknown keys and accepts unquoted/loosely formatted JSON. */
    val lenient: Json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

    /** [lenient] plus coercion of `null`/unknown enum values to the property default. */
    val lenientCoercing: Json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
        }
}
