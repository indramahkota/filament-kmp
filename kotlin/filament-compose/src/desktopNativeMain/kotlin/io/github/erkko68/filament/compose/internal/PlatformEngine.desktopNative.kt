@file:OptIn(io.github.erkko68.filament.InternalFilamentApi::class)

package io.github.erkko68.filament.compose.internal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.viewinterop.currentOpenGlContextHandle
import io.github.erkko68.filament.Engine
import io.github.erkko68.filament.Filament

@kotlin.native.SymbolName("FilaEngine_createSharedOpenGL")
private external fun nativeCreateSharedOpenGL(sharedContext: Long): Long

@kotlin.native.SymbolName("FilaEngine_destroySharedOpenGL")
private external fun nativeDestroySharedOpenGL(engine: Long)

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

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal actual fun rememberPlatformEngine(backend: Engine.Backend): Engine {
    val windowGlContext = currentOpenGlContextHandle()
    return remember(backend, windowGlContext) {
        Filament.init()
        val glContext = if (backend == Engine.Backend.OPENGL || backend == Engine.Backend.DEFAULT) {
            windowGlContext.takeIf { it != 0L } ?: currentOpenGlContext()
        } else {
            0L
        }
        val sharedHandle = if (glContext != 0L) {
            withUnboundOpenGlContext { nativeCreateSharedOpenGL(glContext) }
        } else {
            0L
        }
        val sharedEngine = if (sharedHandle != 0L) {
            Engine(sharedHandle).also {
                DesktopNativeGlEngines.markShared(it)
                println("filament-compose: OpenGL shared context active (0x${glContext.toString(16)}); using zero-copy GPU blit")
            }
        } else {
            null
        }
        val engine = sharedEngine ?: checkNotNull(Engine.create(backend)) { "Failed to create a $backend Engine" }

        Owned(engine, emptyList()) {
            if (DesktopNativeGlEngines.isShared(it)) {
                DesktopNativeGlEngines.unmark(it)
                nativeDestroySharedOpenGL(it.nativeObject)
            } else {
                Engine.destroy(it)
            }
        }
    }.value
}
