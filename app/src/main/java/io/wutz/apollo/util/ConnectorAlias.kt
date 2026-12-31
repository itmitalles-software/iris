package io.wutz.apollo.util

import java.util.Locale

/**
 * Names a connector account (Hermes v0.22.0 `connectors.accounts.rename`, and `alias` on `connectors.connect`).
 *
 * The gateway accepts `^[a-z0-9][a-z0-9-]{0,31}$` only: lowercase letters, digits and hyphens, starting with a
 * letter or digit, at most [MAX_LENGTH] characters. An alias cannot be cleared, only replaced.
 */
object ConnectorAlias {
    const val MAX_LENGTH = 32

    private val pattern = Regex("^[a-z0-9][a-z0-9-]{0," + (MAX_LENGTH - 1) + "}$")

    /** What the user typed, as the candidate alias: surrounding whitespace removed, lowercase. */
    fun normalize(input: String): String = input.trim().lowercase(Locale.ROOT)

    /** True when the gateway would accept [alias] as it is. */
    fun isValid(alias: String): Boolean = pattern.matches(alias)
}
