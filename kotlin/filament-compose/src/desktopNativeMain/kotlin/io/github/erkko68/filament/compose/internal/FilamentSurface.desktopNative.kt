@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class,
)

package io.github.erkko68.filament.compose.internal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.InteropRenderTarget
import androidx.compose.ui.viewinterop.NativeInteropView
import androidx.compose.ui.viewinterop.NativeView
import androidx.compose.ui.viewinterop.OpenGlInteropRenderTarget
import androidx.compose.ui.viewinterop.isOpenGlInteropAvailable
import io.github.erkko68.filament.Engine
import io.github.erkko68.filament.RenderTarget
import io.github.erkko68.filament.Renderer
import io.github.erkko68.filament.SwapChain
import io.github.erkko68.filament.Texture
import io.github.erkko68.filament.View
import io.github.erkko68.filament.Viewport
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlin.concurrent.Volatile
import kotlin.time.TimeSource

private const val SWAP_CHAIN_CONFIG_READABLE = 0x2L
private const val MAX_IN_FLIGHT = 2

private class SharedGlSlot(
    val textureId: Int,
    val framebufferId: Int,
    val color: Texture,
    val depth: Texture,
    val target: RenderTarget,
) {
    val probe = ByteArray(4)
    @Volatile var done = false
}

private class OpenGlSurfaceState(
    private val engine: Engine,
    private val renderer: Renderer,
    private val view: View,
) : AutoCloseable {
    private var width = 0
    private var height = 0
    private var swapChain: SwapChain? = null
    private val slots = mutableListOf<SharedGlSlot>()
    private val inFlight = ArrayDeque<SharedGlSlot>()
    private var lastFinished: SharedGlSlot? = null
    private val clock = TimeSource.Monotonic.markNow()

    fun render(target: OpenGlInteropRenderTarget, onResize: (Double) -> Unit): Boolean {
        if (target.width <= 0 || target.height <= 0) {
            engine.flush()
            return false
        }
        if (target.width != width || target.height != height) {
            releaseResources()
            width = target.width
            height = target.height
            view.viewport = Viewport(0, 0, width, height)
            onResize(width.toDouble() / height.toDouble())
            swapChain = engine.createSwapChain(width, height, 0L)
            repeat(MAX_IN_FLIGHT) {
                val tex = createSharedGlColorTexture(width, height)
                if (tex == 0) {
                    logWarn("Failed to create ${width}x$height shared GL texture")
                    releaseResources()
                    return false
                }
                val fbo = createGlFramebuffer(tex)
                if (fbo == 0) {
                    deleteGlTexture(tex)
                    logWarn("Failed to create framebuffer for shared GL texture $tex")
                    releaseResources()
                    return false
                }
                val color = Texture.Builder()
                    .width(width).height(height)
                    .sampler(Texture.Sampler.SAMPLER_2D)
                    .format(Texture.InternalFormat.RGBA8)
                    .usage(Texture.Usage.COLOR_ATTACHMENT or Texture.Usage.SAMPLEABLE or Texture.Usage.BLIT_SRC)
                    .import(tex.toLong())
                    .build(engine)
                val depth = Texture.Builder()
                    .width(width).height(height)
                    .sampler(Texture.Sampler.SAMPLER_2D)
                    .format(Texture.InternalFormat.DEPTH24)
                    .usage(Texture.Usage.DEPTH_ATTACHMENT)
                    .build(engine)
                val rt = RenderTarget.Builder()
                    .texture(RenderTarget.AttachmentPoint.COLOR, color)
                    .texture(RenderTarget.AttachmentPoint.DEPTH, depth)
                    .build(engine)
                slots.add(SharedGlSlot(tex, fbo, color, depth, rt))
            }
        }

        val chain = swapChain ?: run {
            engine.flush()
            return false
        }
        engine.flush()
        while (inFlight.firstOrNull()?.done == true) {
            lastFinished = inFlight.removeFirst()
        }

        val frameTime = clock.elapsedNow().inWholeNanoseconds
        val slot = slots.firstOrNull { it !in inFlight }
        if (slot == null) {
            renderer.skipFrame(frameTime, Renderer.SkipFrameHint.DISPLAY_STUFFED)
        } else {
            view.renderTarget = slot.target
            if (renderer.beginFrame(chain, frameTime)) {
                renderer.render(view)
                slot.done = false
                renderer.readPixels(
                    slot.target, 0, 0, 1, 1,
                    Texture.PixelBufferDescriptor(slot.probe, slot.probe.size, Texture.Format.RGBA, Texture.Type.UBYTE) {
                        slot.done = true
                    },
                )
                renderer.endFrame()
                inFlight.addLast(slot)
            }
        }
        engine.flush()

        val ready = lastFinished ?: return false
        blitGlFramebuffer(ready.framebufferId, target.framebuffer, width, height)
        return true
    }

    private fun releaseResources() {
        if (slots.isEmpty() && swapChain == null) {
            width = 0
            height = 0
            return
        }
        engine.flushAndWait()
        inFlight.clear()
        lastFinished = null
        view.renderTarget = null
        swapChain?.let { engine.destroy(it) }
        swapChain = null
        val glIds = slots.map { it.framebufferId to it.textureId }
        slots.forEach { slot ->
            engine.destroy(slot.target)
            engine.destroy(slot.color)
            engine.destroy(slot.depth)
        }
        slots.clear()
        if (glIds.isNotEmpty()) {
            // Filament's framebuffers must let go of the imported textures before GL deletes them.
            engine.flushAndWait()
            glIds.forEach { (framebufferId, textureId) ->
                deleteGlFramebuffer(framebufferId)
                deleteGlTexture(textureId)
            }
        }
        width = 0
        height = 0
    }

    override fun close() = releaseResources()
}

private class CpuReadbackSurfaceState(
    private val engine: Engine,
    private val renderer: Renderer,
    private val view: View,
) : AutoCloseable {
    private var width = 0
    private var height = 0
    private var swapChain: SwapChain? = null
    private var inFlight = 0
    private var latestRgba: ByteArray? = null
    private var pendingRgba: ByteArray? = null
    private val clock = TimeSource.Monotonic.markNow()

    fun render(target: InteropRenderTarget, onResize: (Double) -> Unit): Boolean {
        if (target.width <= 0 || target.height <= 0) {
            engine.flush()
            return false
        }
        if (target.width != width || target.height != height) {
            releaseResources()
            width = target.width
            height = target.height
            view.viewport = Viewport(0, 0, width, height)
            onResize(width.toDouble() / height.toDouble())
            swapChain = engine.createSwapChain(width, height, SWAP_CHAIN_CONFIG_READABLE)
        }

        val chain = swapChain ?: run {
            engine.flush()
            return false
        }
        engine.flush()
        val frameTime = clock.elapsedNow().inWholeNanoseconds
        if (inFlight >= MAX_IN_FLIGHT) {
            renderer.skipFrame(frameTime, Renderer.SkipFrameHint.DISPLAY_STUFFED)
        } else {
            view.renderTarget = null
            if (renderer.beginFrame(chain, frameTime)) {
                renderer.render(view)
                val buf = ByteArray(width * height * 4)
                pendingRgba = buf
                inFlight++
                renderer.readPixels(
                    0, 0, width, height,
                    Texture.PixelBufferDescriptor(buf, buf.size, Texture.Format.RGBA, Texture.Type.UBYTE) {
                        latestRgba = buf
                        inFlight--
                    },
                )
                renderer.endFrame()
            }
        }
        engine.flush()

        val rgba = latestRgba ?: return false
        val dst = target.pixels.reinterpret<ByteVar>()
        val stride = target.stride
        for (y in 0 until height) {
            val srcRow = y * width * 4
            val dstRow = y * stride
            for (x in 0 until width) {
                val s = srcRow + x * 4
                val d = dstRow + x * 4
                // Filament outputs RGBA; InteropPixelFormat.Argb8888Premultiplied expects BGRA bytes on LE.
                dst[d] = rgba[s + 2]
                dst[d + 1] = rgba[s + 1]
                dst[d + 2] = rgba[s]
                dst[d + 3] = rgba[s + 3]
            }
        }
        return true
    }

    private fun releaseResources() {
        if (swapChain != null) {
            engine.flushAndWait()
            engine.destroy(swapChain!!)
            swapChain = null
        }
        inFlight = 0
        latestRgba = null
        pendingRgba = null
        width = 0
        height = 0
    }

    override fun close() = releaseResources()
}

@Composable
internal actual fun FilamentSurface(
    modifier: Modifier,
    engine: Engine,
    renderer: Renderer,
    view: View,
    transparent: Boolean,
    renderingEnabled: Boolean,
    onResize: (aspect: Double) -> Unit,
) {
    val currentOnResize by rememberUpdatedState(onResize)
    val useZeroCopyGl = isOpenGlInteropAvailable() && DesktopNativeGlEngines.isShared(engine)
    val gate = rememberPausedFrameGate(renderingEnabled, framesToSettle = 3)

    DisposableEffect(useZeroCopyGl) {
        if (!useZeroCopyGl) {
            logWarn("OpenGL shared context unavailable at composition time; using CPU readback fallback")
        }
        onDispose {}
    }

    if (useZeroCopyGl) {
        val state = remember(engine, renderer, view) { OpenGlSurfaceState(engine, renderer, view) }
        val viewRef = remember(state) { arrayOfNulls<NativeInteropView>(1) }
        NativeView(
            modifier = modifier,
            factory = {
                NativeInteropView.openGl(
                    continuousRendering = false,
                    renderer = { target ->
                        val updated = state.render(target) { aspect -> currentOnResize(aspect) }
                        if (updated) gate.delivered(paused = !renderingEnabled)
                        updated
                    },
                    releaser = { state.close() },
                ).also { viewRef[0] = it }
            },
        )
        FilamentRenderLoop(gate.loopEnabled(renderingEnabled)) {
            viewRef[0]?.requestRender()
        }
    } else {
        val state = remember(engine, renderer, view) { CpuReadbackSurfaceState(engine, renderer, view) }
        val viewRef = remember(state) { arrayOfNulls<NativeInteropView>(1) }
        NativeView(
            modifier = modifier,
            factory = {
                NativeInteropView(
                    continuousRendering = false,
                    renderer = { target ->
                        val updated = state.render(target) { aspect -> currentOnResize(aspect) }
                        if (updated) gate.delivered(paused = !renderingEnabled)
                        updated
                    },
                    releaser = { state.close() },
                ).also { viewRef[0] = it }
            },
        )
        FilamentRenderLoop(gate.loopEnabled(renderingEnabled)) {
            viewRef[0]?.requestRender()
        }
    }
}
