package io.wutz.apollo.ui.common

import androidx.compose.runtime.saveable.Saver

/** Saves a `Set<String>` through `rememberSaveable` without relying on JVM serialization. */
internal val StringSetSaver: Saver<Set<String>, Any> =
    Saver(
        save = { ArrayList(it) },
        restore = { saved ->
            @Suppress("UNCHECKED_CAST")
            (saved as List<String>).toSet()
        },
    )
