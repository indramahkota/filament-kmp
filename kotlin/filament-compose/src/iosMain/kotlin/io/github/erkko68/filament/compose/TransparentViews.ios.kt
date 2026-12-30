package io.github.erkko68.filament.compose

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Whether transparent Filament views lie below the Compose content, so content drawn after a view covers it.
 *
 * Compose erases its own content behind such a view. What should show through the transparent parts has to be an interop
 * view placed before it. By default a transparent view lies on top of all Compose content.
 */
val LocalTransparentViewsBelowContent: ProvidableCompositionLocal<Boolean> = staticCompositionLocalOf { false }
