package dev.openworkbench.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable
private data class VaultEnvelope(val state: StoredState = StoredState(), val credentials: Credentials = Credentials())

/** One encrypted atomic vault keeps endpoint, model, key and state in a coherent generation. */
class EncryptedStore(context: Context) {
    private val directory = context.applicationContext.filesDir.canonicalFile
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val vault = AtomicFile(File(directory, "vault-v1.enc"))
    private val legacyState = AtomicFile(File(directory, "state-v1.enc"))
    private val legacyCredentials = AtomicFile(File(directory, "credentials-v1.enc"))
    private val alias = "openworkbench-state-v1"
    private val maximumBytes = 12 * 1024 * 1024
    private var cached: VaultEnvelope? = null

    suspend fun loadState(): StoredState = withContext(Dispatchers.IO) { mutex.withLock { load().state } }
    suspend fun loadCredentials(): Credentials = withContext(Dispatchers.IO) { mutex.withLock { load().credentials } }
    suspend fun saveState(value: StoredState) = withContext(Dispatchers.IO) { mutex.withLock { save(load().copy(state = value)) } }
    suspend fun saveCredentials(value: Credentials) = withContext(Dispatchers.IO) { mutex.withLock { save(load().copy(credentials = value)) } }
    suspend fun saveConfiguration(state: StoredState, credentials: Credentials) = withContext(Dispatchers.IO) {
        mutex.withLock { load(); save(VaultEnvelope(state, credentials)) }
    }

    private fun load(): VaultEnvelope {
        cached?.let { return it }
        try {
            val current = read(vault, "vault-v1")
            val value = if (current != null) json.decodeFromString<VaultEnvelope>(current) else {
                val oldState = read(legacyState, "state-v1")?.let { json.decodeFromString<StoredState>(it) } ?: StoredState()
                val oldSecrets = read(legacyCredentials, "credentials-v1")?.let { json.decodeFromString<Credentials>(it) } ?: Credentials()
                VaultEnvelope(oldState, oldSecrets)
            }
            require(value.state.schemaVersion in 1..2)
            cached = value
            return value
        } catch (error: LocalStorageException) { throw error }
        catch (_: Exception) { throw LocalStorageException("本机数据无法校验；旧文件没有被清空或覆盖。") }
    }

    private fun save(value: VaultEnvelope) {
        write(vault, "vault-v1", json.encodeToString(value))
        cached = value
        // Migration only follows a fully committed vault, and only touches exact app-owned names.
        for (file in listOf(legacyState, legacyCredentials)) {
            runCatching {
                val target = file.baseFile.canonicalFile
                if (target.parentFile == directory && target.name in setOf("state-v1.enc", "credentials-v1.enc")) file.delete()
            }
        }
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).setRandomizedEncryptionRequired(true).build())
        }.generateKey()
    }

    private fun read(file: AtomicFile, domain: String): String? {
        if (file.baseFile.canonicalFile.parentFile != directory) throw LocalStorageException("本机数据路径异常，未访问外部文件。")
        val data = try {
            file.openRead().use { stream ->
                val output = ByteArrayOutputStream(); val buffer = ByteArray(8192)
                while (true) { val count = stream.read(buffer); if (count < 0) break
                    if (output.size() + count > maximumBytes) throw LocalStorageException("本机数据超过读取上限。")
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        } catch (_: FileNotFoundException) {
            if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) throw LocalStorageException("现有数据无法打开；不会当作空数据覆盖。")
            return null
        }
        try {
            require(data.size >= 30 && data[0] == 1.toByte() && data[1].toInt() == 12)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data.copyOfRange(2, 14)))
            cipher.updateAAD(domain.toByteArray(Charsets.UTF_8))
            return cipher.doFinal(data.copyOfRange(14, data.size)).toString(Charsets.UTF_8)
        } catch (_: Exception) { throw LocalStorageException("本机加密校验失败；旧文件没有被覆盖。") }
    }

    private fun write(file: AtomicFile, domain: String, text: String) {
        if (file.baseFile.canonicalFile.parentFile != directory) throw LocalStorageException("本机写入路径异常。")
        val plain = text.toByteArray(Charsets.UTF_8)
        if (plain.size + 64 > maximumBytes) throw LocalStorageException("本机数据超过存储上限，请先整理对话或草稿。")
        val data = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, key())
            cipher.updateAAD(domain.toByteArray(Charsets.UTF_8))
            byteArrayOf(1, cipher.iv.size.toByte()) + cipher.iv + cipher.doFinal(plain)
        } catch (_: Exception) { throw LocalStorageException("无法使用系统密钥库加密；未写入明文。") }
        var output: FileOutputStream? = null
        try { output = file.startWrite(); output.write(data); file.finishWrite(output) }
        catch (_: Exception) { if (output != null) file.failWrite(output); throw LocalStorageException("本机写入失败，保留上一个完整版本。") }
    }
}
class LocalStorageException(message: String) : Exception(message)
