package buildlogic.filament

import buildlogic.cmake.linkCApi
import buildlogic.platform.FilamentTarget
import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.konan.target.KonanTarget

// Filament archives each module's C API needs beyond its dependencies' (klibs carry them to the final link).
private val MODULE_ARCHIVES = mapOf(
    "filament" to listOf("filament", "backend", "utils", "geometry", "ibl-lite", "filaflat", "filabridge", "smol-v", "zstd", "meshoptimizer"),
    "filamat" to listOf("filamat", "shaders", "filabridge", "filaflat"),
    "filament-utils" to listOf("filament-iblprefilter", "camutils", "image", "imageio-lite", "ktxreader", "basis_transcoder", "stb"),
    "gltfio" to listOf("gltfio_core", "dracodec", "basis_transcoder", "mikktspace", "stb", "image", "imageio-lite", "ktxreader", "uberarchive", "uberzlib"),
)

private const val IOS_LINKER_OPTS =
    "-lc++ -lz -framework Metal -framework UIKit -framework CoreVideo -framework QuartzCore -framework CoreGraphics -framework Foundation -framework OpenGLES"

private const val MACOS_LINKER_OPTS =
    "-lc++ -lz -framework Metal -framework Cocoa -framework CoreVideo -framework QuartzCore -framework CoreGraphics -framework Foundation -framework OpenGL"

private const val LINUX_LINKER_OPTS =
    "-lstdc++ -lGL -ldl -lpthread -lm"

/** Packs a binding [module]'s C API and its Filament archives into the klib ([linkCApi]); nothing for other modules. */
fun KotlinNativeTarget.linkFilamentCApi(project: Project, module: String) {
    val linkerOpts = when (konanTarget) {
        KonanTarget.IOS_ARM64, KonanTarget.IOS_SIMULATOR_ARM64 -> IOS_LINKER_OPTS
        KonanTarget.MACOS_ARM64 -> MACOS_LINKER_OPTS
        KonanTarget.LINUX_X64, KonanTarget.LINUX_ARM64 -> LINUX_LINKER_OPTS
        KonanTarget.MINGW_X64 -> ""
        else -> return
    }
    val archives = if (konanTarget == KonanTarget.MINGW_X64) {
        emptyList()
    } else {
        MODULE_ARCHIVES[module] ?: return
    }
    if (konanTarget == KonanTarget.MINGW_X64 && module !in MODULE_ARCHIVES) return
    linkCApi(project, module, archives, linkerOpts)
}
