package com.anilili.data.extensions

import android.content.Context
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Bytes and identity only. A matching digest does not grant publisher or execution authority. */
internal data class NativeExtensionArtifact(val bytes: Long, val sha256: String) {
    init {
        require(bytes in 1..MAX_NATIVE_EXTENSION_BYTES && EXTENSION_HASH.matches(sha256))
    }
}

internal const val MAX_NATIVE_EXTENSION_BYTES = 64L * 1024 * 1024
private const val MAX_NATIVE_STORAGE_BYTES = 128L * 1024 * 1024
private const val MAX_NATIVE_FILES = 256

/**
 * Streaming, device-local code storage, not a second installation registry. The registry must
 * authorize staging/commit/load and retain the current/rollback descriptors. Never execute a
 * staged file. Installed bytes are rechecked before a loader may inspect them; no trust is cached.
 */
internal class NativeExtensionFiles(
    context: Context,
    private val readOnly: (File) -> Boolean = { it.setReadOnly() },
) {
    private val root = File(context.noBackupFilesDir.canonicalFile, "native-extensions").absoluteFile

    internal class Staged internal constructor(
        internal val store: NativeExtensionFiles,
        internal val file: File,
        val artifact: NativeExtensionArtifact,
    ) : Closeable {
        internal var completed = false
        override fun close() = synchronized(this) {
            if (!completed) {
                check(!file.exists() || file.delete()) { "Native staging cleanup failed" }
                completed = true
            }
        }
        override fun toString(): String = "StagedNativeExtension"
    }

    suspend fun stage(artifact: NativeExtensionArtifact, open: suspend () -> InputStream): Staged =
        stageInternal(artifact, artifact.bytes, open)

    /** Identify unsigned/native repository bytes for review; the resulting digest is not trust. */
    suspend fun stageUnreviewed(maxBytes: Long = MAX_NATIVE_EXTENSION_BYTES, open: suspend () -> InputStream): Staged {
        require(maxBytes in 1..MAX_NATIVE_EXTENSION_BYTES)
        return stageInternal(null, maxBytes, open)
    }

    private suspend fun stageInternal(expected: NativeExtensionArtifact?, limit: Long, open: suspend () -> InputStream): Staged {
        var prepared: Staged? = null
        try {
            return withContext(Dispatchers.IO) {
                admission.withLock {
                    directory()
                    val files = requireNotNull(root.listFiles())
                    require(files.size < MAX_NATIVE_FILES && files.all { owned(it) && it.isFile && it.length() in 0..MAX_NATIVE_EXTENSION_BYTES }) { "Native storage is unavailable" }
                    require(files.sumOf { it.length() } <= MAX_NATIVE_STORAGE_BYTES - limit) { "Native storage limit reached" }
                    val scratch = File.createTempFile("stage-", ".part", root)
                    try {
                        val operation = currentCoroutineContext()
                        val observed = FileOutputStream(scratch).use { output ->
                            // Android 14+ DCL requires read-only BEFORE writing through this open fd.
                            check(readOnly(scratch) && !scratch.canWrite()) { "Native code could not be made read-only" }
                            open().use { input -> copyBounded(input, output, limit, operation) }.also {
                                require(expected == null || it == expected) { "Native code integrity failure" }
                                output.fd.sync()
                            }
                        }
                        operation.ensureActive()
                        Staged(this@NativeExtensionFiles, scratch, observed).also { prepared = it }
                    } catch (failure: Throwable) {
                        if (!scratch.delete() && scratch.exists()) failure.addSuppressed(IllegalStateException("Native staging cleanup failed"))
                        throw failure
                    }
                }
            }
        } catch (failure: Throwable) {
            // withContext can discard a completed IO result when its caller was cancelled.
            try { prepared?.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    /** Persist bytes only; the registry's final authority/CAS decides whether installation changes. */
    suspend fun commit(staged: Staged): File = withContext(Dispatchers.IO) {
        admission.withLock {
            directory()
            val operation = currentCoroutineContext()
            synchronized(staged) {
                check(staged.store === this@NativeExtensionFiles && !staged.completed) { "Native staging is not current" }
                verify(staged.file, staged.artifact, operation)
                val destination = installed(staged.artifact)
                if (destination.exists()) {
                    // Shared immutable content is not shared installation or publisher authority.
                    verify(destination, staged.artifact, operation)
                    check(staged.file.delete()) { "Native staging cleanup failed" }
                } else {
                    operation.ensureActive()
                    check(staged.file.renameTo(destination)) { "Native code publication failed" }
                }
                staged.completed = true
                destination
            }
        }
    }

    /** Registry authorization must be rechecked after this IO and before executing any code. */
    suspend fun verifiedFile(artifact: NativeExtensionArtifact): File = withContext(Dispatchers.IO) {
        admission.withLock {
            directory()
            installed(artifact).also { verify(it, artifact, currentCoroutineContext()) }
        }
    }

    /** Metadata inspection only. Closing/publishing a stage cannot race this inspection. */
    suspend fun <T> withVerifiedStaging(staged: Staged, inspect: (File) -> T): T = withContext(Dispatchers.IO) {
        admission.withLock {
            directory()
            val operation = currentCoroutineContext()
            synchronized(staged) {
                check(staged.store === this@NativeExtensionFiles && !staged.completed) { "Native staging is not current" }
                verify(staged.file, staged.artifact, operation)
                inspect(staged.file).also { operation.ensureActive() }
            }
        }
    }

    private fun directory() {
        check((root.isDirectory || root.mkdirs()) && root.canonicalFile == root) { "Native storage is unavailable" }
    }

    private fun owned(file: File): Boolean = file.absoluteFile.parentFile == root && file.canonicalFile == file.absoluteFile
    private fun installed(artifact: NativeExtensionArtifact): File = File(root, "${artifact.sha256}.native")

    private fun verify(file: File, artifact: NativeExtensionArtifact, operation: CoroutineContext) {
        require(owned(file) && file.isFile && file.length() == artifact.bytes && !file.canWrite()) { "Native code integrity failure" }
        require(file.inputStream().use { copyBounded(it, null, artifact.bytes, operation) } == artifact) { "Native code integrity failure" }
    }

    private fun copyBounded(input: InputStream, output: FileOutputStream?, limit: Long, operation: CoroutineContext): NativeExtensionArtifact {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            operation.ensureActive()
            // At most one byte beyond the declared/global limit is read, even for endless input.
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), limit - total + 1).toInt())
            if (count == -1) break
            require(count > 0 && count <= limit - total) { "Native code size mismatch" }
            digest.update(buffer, 0, count)
            output?.write(buffer, 0, count)
            total += count
        }
        operation.ensureActive()
        return NativeExtensionArtifact(total, extensionSha256Hex(digest.digest()))
    }

    private fun extensionSha256Hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }

    private companion object {
        // All store instances share the bound; a second caller cannot double-admit the same budget.
        val admission = Mutex()
    }
}
