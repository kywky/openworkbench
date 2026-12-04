package dev.openworkbench.android.runtime

import android.content.Context
import dev.openworkbench.core.runtime.PythonRuntimeFile
import dev.openworkbench.core.runtime.PythonRuntimeManifest
import dev.openworkbench.core.runtime.PythonRuntimeManifestParser
import dev.openworkbench.core.runtime.RuntimeInstallProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import okhttp3.Authenticator
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import java.security.MessageDigest
import java.util.UUID

/** No shared HTTP client/interceptors, auth headers, external storage or executable permissions. */
internal class PythonRuntimeInstaller(context: Context) {
    private val context = context.applicationContext
    private val parent = context.noBackupFilesDir.canonicalFile
    private val root = File(parent, "runtime")
    private val versionName = "pyodide-0.27.7-verified-9c45b916001a750f"
    val manifest: PythonRuntimeManifest by lazy {
        val text = context.assets.open("runtime/manifest.json").use { input ->
            val bytes = input.readBytesBounded(16 * 1024)
            bytes.toString(Charsets.UTF_8)
        }
        PythonRuntimeManifestParser.parse(text)
    }
    companion object { private val installMutex = Mutex() }
    private val downloadClient = OkHttpClient.Builder()
        .cookieJar(CookieJar.NO_COOKIES).authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS).cache(null).build()

    private fun verifyRoot(): File {
        // Equality, not a broad prefix: never follow a substituted runtime-root symlink.
        check(parent.canonicalFile == parent && root.canonicalFile == root.absoluteFile) { "Unsafe runtime directory" }
        check(!root.exists() || root.isDirectory) { "Invalid runtime directory" }
        return root
    }

    private fun guardedChild(path: File): File {
        val base = verifyRoot().absoluteFile
        val absolute = path.absoluteFile
        check(absolute != base && absolute.toPath().normalize().startsWith(base.toPath())) { "Runtime path is outside its private root" }
        check(absolute.canonicalFile == absolute) { "Runtime symlink or noncanonical path denied" }
        return absolute
    }

    private fun installDirectory() = guardedChild(File(root, versionName))

    suspend fun inspect(): Boolean = withContext(Dispatchers.IO) {
        installMutex.withLock { verifiedDirectory() != null }
    }

    private fun verifiedDirectory(): File? {
        val dir = installDirectory()
        if (!dir.isDirectory) return null
        val listed = dir.listFiles() ?: return null
        if (listed.size != manifest.files.size || listed.map { it.name }.toSet() != manifest.files.map { it.name }.toSet()) return null
        return try {
            manifest.files.forEach { file -> openVerified(dir, file).close() }
            dir
        } catch (_: Exception) { null }
    }

    suspend fun install(progress: (RuntimeInstallProgress) -> Unit) = withContext(Dispatchers.IO) {
        installMutex.withLock {
            if (verifiedDirectory() != null) {
                progress(RuntimeInstallProgress(manifest.totalBytes, manifest.totalBytes))
                return@withLock
            }
            verifyRoot()
            check(root.isDirectory || root.mkdirs()) { "Could not create runtime directory" }
            // Only our concrete UUID staging names are eligible for crash-leftover cleanup.
            val stagingName = Regex("staging-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
            checkNotNull(root.listFiles()) { "Could not inspect runtime root" }
                .filter { stagingName.matches(it.name) }.forEach(::deleteGuarded)
            val staging = guardedChild(File(root, "staging-${UUID.randomUUID()}"))
            check(staging.mkdir()) { "Could not create runtime staging directory" }
            var downloaded = 0L
            try {
                manifest.files.forEach { spec ->
                    currentCoroutineContext().ensureActive()
                    val target = guardedChild(File(staging, spec.name))
                    check(!target.exists()) { "Runtime staging collision" }
                    // Exact HTTPS URL only. Redirects are forbidden, including same-host redirects.
                    val call = downloadClient.newCall(Request.Builder().url(spec.url)
                        .header("Accept-Encoding", "identity").header("Accept", "application/octet-stream").get().build())
                    call.execute().use { response ->
                        check(response.request.url.toString() == spec.url && response.code == 200) { "Runtime CDN request failed" }
                        val body = checkNotNull(response.body) { "Runtime CDN returned no body" }
                        val declared = body.contentLength()
                        check(declared == -1L || declared == spec.bytes) { "Runtime download size mismatch" }
                        val encoding = response.header("Content-Encoding")
                        check(encoding == null || encoding.equals("identity", ignoreCase = true)) { "Unexpected runtime content encoding" }
                        val digest = MessageDigest.getInstance("SHA-256")
                        var fileBytes = 0L
                        body.byteStream().use { source ->
                            target.outputStream().use { output ->
                                val buffer = ByteArray(32 * 1024)
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val count = source.read(buffer)
                                    if (count < 0) break
                                    fileBytes += count
                                    check(fileBytes <= spec.bytes && downloaded + count <= manifest.totalBytes) { "Runtime download exceeds pinned bounds" }
                                    digest.update(buffer, 0, count)
                                    output.write(buffer, 0, count)
                                    downloaded += count
                                    progress(RuntimeInstallProgress(downloaded, manifest.totalBytes, spec.name))
                                }
                                output.flush()
                                output.fd.sync()
                            }
                        }
                        check(fileBytes == spec.bytes && digest.digest().hex() == spec.sha256) { "Runtime checksum mismatch" }
                    }
                }
                // Recheck every staged file before publishing the immutable version.
                manifest.files.forEach { openVerified(staging, it).close() }
                val destination = installDirectory()
                if (verifiedDirectory() != null) return@withLock
                // Only a corrupt copy of this exact version can be removed; prior versions remain.
                if (destination.exists()) deleteGuarded(destination)
                val checkedSource = guardedChild(staging)
                val checkedTarget = guardedChild(destination)
                check(!checkedTarget.exists() && checkedSource.renameTo(checkedTarget)) { "Could not publish verified runtime" }
                check(verifiedDirectory() != null) { "Published runtime verification failed" }
                progress(RuntimeInstallProgress(manifest.totalBytes, manifest.totalBytes))
            } finally {
                if (staging.exists()) deleteGuarded(staging)
            }
        }
    }

    /** Used on WebView IO callbacks. The same open handle is hashed then rewound before serving. */
    fun openVerifiedFile(name: String): InputStream? {
        val spec = manifest.files.singleOrNull { it.name == name } ?: return null
        return try { openVerified(installDirectory(), spec) } catch (_: Exception) { null }
    }

    private fun openVerified(dir: File, spec: PythonRuntimeFile): InputStream {
        guardedChild(dir)
        val path = guardedChild(File(dir, spec.name))
        check(path.isFile && path.length() == spec.bytes) { "Missing or changed runtime file" }
        val source = FileInputStream(path)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(32 * 1024)
            var countTotal = 0L
            while (true) {
                val count = source.read(buffer)
                if (count < 0) break
                countTotal += count
                check(countTotal <= spec.bytes) { "Runtime file grew beyond bounds" }
                digest.update(buffer, 0, count)
            }
            check(countTotal == spec.bytes && digest.digest().hex() == spec.sha256) { "Runtime file verification failed" }
            source.channel.position(0)
            return BufferedInputStream(source)
        } catch (error: Throwable) { source.close(); throw error }
    }

    private fun deleteGuarded(path: File) {
        // Check every concrete absolute target before each deletion; no deleteRecursively symlink walk.
        val checked = guardedChild(path)
        if (checked.isDirectory) {
            val children = checkNotNull(checked.listFiles()) { "Could not inspect runtime directory" }
            children.forEach(::deleteGuarded)
        }
        val target = guardedChild(checked)
        check(target.delete() || !target.exists()) { "Could not remove runtime staging file" }
    }
}

internal fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }
internal fun InputStream.readBytesBounded(max: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    var total = 0
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        total += count
        check(total <= max) { "Asset exceeds runtime bounds" }
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}
