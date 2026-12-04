package dev.openworkbench.core.runtime

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Test
import java.io.File
import kotlin.test.*

class PythonRuntimeManifestTest {
    private fun shippedManifest(): String {
        val relative = "app/src/main/assets/runtime/manifest.json"
        return sequenceOf(File(relative), File("../$relative"))
            .firstOrNull { it.isFile }?.readText() ?: error("App-shipped runtime manifest missing")
    }

    @Test fun exactOfficialReleaseIsPinnedWithClassicAsmLoader() {
        val manifest = PythonRuntimeManifestParser.parse(shippedManifest())
        assertEquals("0.27.7", manifest.version)
        assertEquals(13_863_019L, manifest.totalBytes)
        assertEquals(6, manifest.files.size)
        assertTrue(manifest.files.any { it.name == "pyodide.js" })
        assertTrue(manifest.files.any { it.name == "pyodide.asm.js" })
        assertFalse(manifest.files.any { it.name == "pyodide.asm.mjs" })
        manifest.files.forEach { assertEquals(PythonRuntimeManifestParser.CDN_BASE + it.name, it.url) }
    }

    @Test fun versionUrlHashSizeAndSetCannotBeChangedAtInstallTime() {
        val manifest = PythonRuntimeManifestParser.parse(shippedManifest())
        fun reject(value: PythonRuntimeManifest) = assertFailsWith<IllegalArgumentException> {
            PythonRuntimeManifestParser.parse(Json.encodeToString(value))
        }
        reject(manifest.copy(version = "latest"))
        reject(manifest.copy(totalBytes = 0))
        reject(manifest.copy(license = "MIT"))
        reject(manifest.copy(sourceArchive = "https://evil.invalid/a.tgz"))
        reject(manifest.copy(files = manifest.files.dropLast(1)))
        reject(manifest.copy(files = manifest.files + manifest.files.first()))
        val first = manifest.files.first()
        reject(manifest.copy(files = listOf(first.copy(url = "https://evil.invalid/pyodide.js")) + manifest.files.drop(1)))
        reject(manifest.copy(files = listOf(first.copy(bytes = first.bytes + 1)) + manifest.files.drop(1)))
        reject(manifest.copy(files = listOf(first.copy(sha256 = "0".repeat(64))) + manifest.files.drop(1)))
        reject(manifest.copy(files = listOf(first.copy(name = "../pyodide.js")) + manifest.files.drop(1)))
    }
}
