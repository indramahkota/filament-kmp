package io.github.erkko68.filament.compose.internal

/**
 * Minimal OpenGL context and framebuffer helpers for zero-copy Filament-to-Skia composition
 * inside Compose Native's SDL3 OpenGL window.
 */
internal expect fun currentOpenGlContext(): Long

/** Runs [block] with the calling thread's current GL context unbound so a backend thread can share it. */
internal expect fun <T> withUnboundOpenGlContext(block: () -> T): T

internal expect fun createSharedGlColorTexture(width: Int, height: Int): Int

internal expect fun deleteGlTexture(textureId: Int)

internal expect fun createGlFramebuffer(textureId: Int): Int

internal expect fun deleteGlFramebuffer(framebufferId: Int)

internal expect fun blitGlFramebuffer(
    readFramebuffer: Int,
    drawFramebuffer: Int,
    width: Int,
    height: Int,
)
