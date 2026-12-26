@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.erkko68.filament.compose.internal

import kotlinx.cinterop.CFunction
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.invoke
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toLong
import kotlinx.cinterop.value
import platform.opengl32.GL_COLOR_BUFFER_BIT
import platform.opengl32.GL_LINEAR
import platform.opengl32.GL_NEAREST
import platform.opengl32.GL_TEXTURE_2D
import platform.opengl32.GL_TEXTURE_BINDING_2D
import platform.opengl32.GL_TEXTURE_MAG_FILTER
import platform.opengl32.GL_TEXTURE_MIN_FILTER
import platform.opengl32.glBindTexture
import platform.opengl32.glDeleteTextures
import platform.opengl32.glFlush
import platform.opengl32.glGenTextures
import platform.opengl32.glGetError
import platform.opengl32.glGetIntegerv
import platform.opengl32.glTexParameteri
import platform.windows.wglGetCurrentContext
import platform.windows.wglGetCurrentDC
import platform.windows.wglGetProcAddress
import platform.windows.wglMakeCurrent

private const val GL_RGBA8 = 0x8058
private const val GL_FRAMEBUFFER = 0x8D40
private const val GL_READ_FRAMEBUFFER = 0x8CA8
private const val GL_DRAW_FRAMEBUFFER = 0x8CA9
private const val GL_READ_FRAMEBUFFER_BINDING = 0x8CAA
private const val GL_DRAW_FRAMEBUFFER_BINDING = 0x8CA6
private const val GL_COLOR_ATTACHMENT0 = 0x8CE0
private const val GL_FRAMEBUFFER_COMPLETE = 0x8CD5
private const val GL_NO_ERROR = 0u

private typealias GlTexStorage2DFn = CFunction<(target: UInt, levels: Int, internalFormat: UInt, width: Int, height: Int) -> Unit>
private typealias GlGenFramebuffersFn = CFunction<(n: Int, framebuffers: CPointer<UIntVar>) -> Unit>
private typealias GlDeleteFramebuffersFn = CFunction<(n: Int, framebuffers: CPointer<UIntVar>) -> Unit>
private typealias GlBindFramebufferFn = CFunction<(target: UInt, framebuffer: UInt) -> Unit>
private typealias GlFramebufferTexture2DFn = CFunction<(target: UInt, attachment: UInt, textarget: UInt, texture: UInt, level: Int) -> Unit>
private typealias GlCheckFramebufferStatusFn = CFunction<(target: UInt) -> UInt>
private typealias GlBlitFramebufferFn = CFunction<(
    srcX0: Int, srcY0: Int, srcX1: Int, srcY1: Int,
    dstX0: Int, dstY0: Int, dstX1: Int, dstY1: Int,
    mask: UInt, filter: UInt,
) -> Unit>

private inline fun <reified T : CFunction<*>> loadGlProc(name: String): CPointer<T>? =
    wglGetProcAddress(name)?.reinterpret()

internal actual fun currentOpenGlContext(): Long =
    wglGetCurrentContext()?.toLong() ?: 0L

internal actual fun <T> withUnboundOpenGlContext(block: () -> T): T {
    val prevDc = wglGetCurrentDC()
    val prevCtx = wglGetCurrentContext()
    if (prevCtx != null) {
        wglMakeCurrent(null, null)
    }
    return try {
        block()
    } finally {
        if (prevCtx != null) {
            wglMakeCurrent(prevDc, prevCtx)
        }
    }
}

internal actual fun createSharedGlColorTexture(width: Int, height: Int): Int {
    val texStorage2D = loadGlProc<GlTexStorage2DFn>("glTexStorage2D") ?: return 0
    return memScoped {
        val prev = alloc<IntVar>()
        glGetIntegerv(GL_TEXTURE_BINDING_2D.toUInt(), prev.ptr)
        val tex = alloc<UIntVar>()
        glGenTextures(1, tex.ptr)
        glBindTexture(GL_TEXTURE_2D.toUInt(), tex.value)
        texStorage2D(GL_TEXTURE_2D.toUInt(), 1, GL_RGBA8.toUInt(), width, height)
        glTexParameteri(GL_TEXTURE_2D.toUInt(), GL_TEXTURE_MIN_FILTER.toUInt(), GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D.toUInt(), GL_TEXTURE_MAG_FILTER.toUInt(), GL_LINEAR)
        glBindTexture(GL_TEXTURE_2D.toUInt(), prev.value.toUInt())
        glFlush()
        if (glGetError() == GL_NO_ERROR) tex.value.toInt() else {
            glDeleteTextures(1, tex.ptr)
            0
        }
    }
}

internal actual fun deleteGlTexture(textureId: Int) {
    if (textureId == 0 || wglGetCurrentContext() == null) return
    memScoped {
        val tex = alloc<UIntVar>()
        tex.value = textureId.toUInt()
        glDeleteTextures(1, tex.ptr)
    }
}

internal actual fun createGlFramebuffer(textureId: Int): Int {
    val genFbo = loadGlProc<GlGenFramebuffersFn>("glGenFramebuffers") ?: return 0
    val bindFbo = loadGlProc<GlBindFramebufferFn>("glBindFramebuffer") ?: return 0
    val attachTex = loadGlProc<GlFramebufferTexture2DFn>("glFramebufferTexture2D") ?: return 0
    val checkStatus = loadGlProc<GlCheckFramebufferStatusFn>("glCheckFramebufferStatus") ?: return 0
    val delFbo = loadGlProc<GlDeleteFramebuffersFn>("glDeleteFramebuffers") ?: return 0
    return memScoped {
        val prevDraw = alloc<IntVar>()
        val prevRead = alloc<IntVar>()
        glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING.toUInt(), prevDraw.ptr)
        glGetIntegerv(GL_READ_FRAMEBUFFER_BINDING.toUInt(), prevRead.ptr)
        val fbo = alloc<UIntVar>()
        genFbo(1, fbo.ptr)
        bindFbo(GL_FRAMEBUFFER.toUInt(), fbo.value)
        attachTex(GL_FRAMEBUFFER.toUInt(), GL_COLOR_ATTACHMENT0.toUInt(), GL_TEXTURE_2D.toUInt(), textureId.toUInt(), 0)
        val complete = checkStatus(GL_FRAMEBUFFER.toUInt()) == GL_FRAMEBUFFER_COMPLETE.toUInt()
        bindFbo(GL_DRAW_FRAMEBUFFER.toUInt(), prevDraw.value.toUInt())
        bindFbo(GL_READ_FRAMEBUFFER.toUInt(), prevRead.value.toUInt())
        if (complete) {
            fbo.value.toInt()
        } else {
            delFbo(1, fbo.ptr)
            0
        }
    }
}

internal actual fun deleteGlFramebuffer(framebufferId: Int) {
    if (framebufferId == 0 || wglGetCurrentContext() == null) return
    val delFbo = loadGlProc<GlDeleteFramebuffersFn>("glDeleteFramebuffers") ?: return
    memScoped {
        val fbo = alloc<UIntVar>()
        fbo.value = framebufferId.toUInt()
        delFbo(1, fbo.ptr)
    }
}

internal actual fun blitGlFramebuffer(
    readFramebuffer: Int,
    drawFramebuffer: Int,
    width: Int,
    height: Int,
) {
    val bindFbo = loadGlProc<GlBindFramebufferFn>("glBindFramebuffer") ?: return
    val blitFbo = loadGlProc<GlBlitFramebufferFn>("glBlitFramebuffer") ?: return
    memScoped {
        val prevDraw = alloc<IntVar>()
        val prevRead = alloc<IntVar>()
        glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING.toUInt(), prevDraw.ptr)
        glGetIntegerv(GL_READ_FRAMEBUFFER_BINDING.toUInt(), prevRead.ptr)
        bindFbo(GL_READ_FRAMEBUFFER.toUInt(), readFramebuffer.toUInt())
        bindFbo(GL_DRAW_FRAMEBUFFER.toUInt(), drawFramebuffer.toUInt())
        blitFbo(
            0, 0, width, height,
            0, 0, width, height,
            GL_COLOR_BUFFER_BIT.toUInt(),
            GL_NEAREST.toUInt(),
        )
        bindFbo(GL_DRAW_FRAMEBUFFER.toUInt(), prevDraw.value.toUInt())
        bindFbo(GL_READ_FRAMEBUFFER.toUInt(), prevRead.value.toUInt())
    }
}
