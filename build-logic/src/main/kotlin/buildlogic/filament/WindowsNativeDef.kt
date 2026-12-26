package buildlogic.filament

import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.TaskProvider
import org.gradle.kotlin.dsl.register
import org.gradle.process.ExecOperations
import java.io.File
import javax.inject.Inject

/** Generates a Windows module-definition (.def) file exporting every Fila* symbol in api-manifest.json. */
abstract class GenerateWindowsDefTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val manifestFile: RegularFileProperty

    @get:OutputFile
    abstract val defFile: RegularFileProperty

    @TaskAction
    fun generate() {
        val text = manifestFile.get().asFile.readText()
        val symbols = Regex(""""name"\s*:\s*"([^"]+)"""")
            .findAll(text)
            .map { it.groupValues[1] }
            .toSortedSet()
        symbols.add("FilaEngine_createSharedOpenGL")
        symbols.add("FilaEngine_destroySharedOpenGL")
        check(symbols.isNotEmpty()) { "No symbols found in ${manifestFile.get().asFile}" }
        val out = defFile.get().asFile
        out.parentFile.mkdirs()
        out.writeText(buildString {
            appendLine("LIBRARY filament-c")
            appendLine("EXPORTS")
            symbols.forEach { appendLine("    $it") }
        })
    }
}

/** Generates a MinGW import library (.dll.a) from [defFile] using Kotlin/Native's bundled dlltool.exe. */
abstract class GenerateMingwImportLibTask @Inject constructor(
    private val exec: ExecOperations,
) : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val defFile: RegularFileProperty

    @get:OutputFile
    abstract val importLibFile: RegularFileProperty

    @TaskAction
    fun generate() {
        val dlltool = findKonanDlltool()
        val out = importLibFile.get().asFile
        out.parentFile.mkdirs()
        exec.exec {
            commandLine(
                dlltool.absolutePath,
                "-m", "i386:x86-64",
                "-d", defFile.get().asFile.absolutePath,
                "-D", "filament-c.dll",
                "-l", out.absolutePath,
            )
        }
    }

    private fun findKonanDlltool(): File {
        val konanHome = System.getenv("KONAN_DATA_DIR")?.let(::File)
            ?: File(System.getProperty("user.home"), ".konan")
        val deps = konanHome.resolve("dependencies")
        val mingwDirs = deps.listFiles { f -> f.isDirectory && f.name.startsWith("msys2-mingw-w64-x86_64-") }
            .orEmpty()
            .sortedByDescending { it.name }
        for (dir in mingwDirs) {
            val candidate = dir.resolve("bin/dlltool.exe")
            if (candidate.isFile) return candidate
        }
        error("Could not locate dlltool.exe under ${deps.absolutePath}. Compile a mingwX64 Kotlin target once to populate Konan dependencies.")
    }
}

fun Project.registerWindowsNativeExports(): Pair<TaskProvider<GenerateWindowsDefTask>, TaskProvider<GenerateMingwImportLibTask>> {
    val outDir = layout.buildDirectory.dir("filament-c/windows-x64-mingw")
    val defTask = tasks.register<GenerateWindowsDefTask>("generateWindowsDef") {
        group = "filament"
        description = "Generates filament-c.def exporting every Fila* C API symbol."
        manifestFile.set(rootProject.layout.projectDirectory.file("c/api-manifest.json"))
        defFile.set(outDir.map { it.file("filament-c.def") })
    }
    val importLibTask = tasks.register<GenerateMingwImportLibTask>("mingwImportLib_windows-x64") {
        group = "filament"
        description = "Generates libfilament-c.dll.a for Kotlin/Native mingwX64 linking."
        dependsOn(defTask)
        defFile.set(defTask.flatMap { it.defFile })
        importLibFile.set(outDir.map { it.file("libfilament-c.dll.a") })
    }
    return defTask to importLibTask
}
