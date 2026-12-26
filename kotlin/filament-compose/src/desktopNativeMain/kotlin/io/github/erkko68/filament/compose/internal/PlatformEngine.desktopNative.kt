package io.github.erkko68.filament.compose.internal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import io.github.erkko68.filament.Engine
import io.github.erkko68.filament.Filament

/** Tracks which engines were created sharing the active window's OpenGL context. */
internal object DesktopNativeGlEngines {
    private val sharedEngines = mutableSetOf<Engine>()

    fun markShared(engine: Engine) {
        sharedEngines.add(engine)
    }

    fun isShared(engine: Engine): Boolean = engine in sharedEngines

    fun unmark(engine: Engine) {
        sharedEngines.remove(engine)
    }
}

@Composable
internal actual fun rememberPlatformEngine(backend: Engine.Backend): Engine =
    remember(backend) {
        Filament.init()
        val glContext = if (backend == Engine.Backend.OPENGL || backend == Engine.Backend.DEFAULT) {
            currentOpenGlContext()
        } else {
            0L
        }
        val engine = if (glContext != 0L) {
            Engine.create(Engine.Backend.OPENGL, sharedContext = glContext)?.also {
                DesktopNativeGlEngines.markShared(it)
            }
        } else {
            null
        } ?: checkNotNull(Engine.create(backend)) { "Failed to create a $backend Engine" }

        Owned(engine, emptyList()) {
            DesktopNativeGlEngines.unmark(it)
            Engine.destroy(it)
        }
    }.value
