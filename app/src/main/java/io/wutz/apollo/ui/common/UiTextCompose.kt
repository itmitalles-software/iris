package io.wutz.apollo.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalResources
import io.wutz.apollo.util.UiText
import io.wutz.apollo.util.resolve

/** Resolves this text in composition (recomposes when the configuration, e.g. the locale, changes). */
@Composable
@ReadOnlyComposable
fun UiText.asString(): String = resolve(LocalResources.current)
