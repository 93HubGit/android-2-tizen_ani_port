package com.anilili.data.extensions

import android.content.Context
import android.os.Build
import android.util.AtomicFile
import com.anilili.BuildConfig
import java.io.Closeable
import java.io.File
import java.util.UUID
import kotlinx.serialization.json.*

/** Public code/load receipts only. A process death must require an explicit retry, not boot loading. */
internal class NativeRuntimeRecovery(context: Context,
    private val hostBuild: String = "${BuildConfig.APPLICATION_ID}:${BuildConfig.VERSION_CODE}:${BuildConfig.GIT_SHA}",
    private val abi: String = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown") {
    private val root = File(context.noBackupFilesDir.canonicalFile, "native-runtime").absoluteFile
    private val caches = File(context.codeCacheDir.canonicalFile, "native-runtime").absoluteFile
    init { require(hostBuild.length in 1..256 && hostBuild.none { it < ' ' }); require(abi.matches(Regex("[A-Za-z0-9_-]{1,64}"))) }

    internal inner class Load internal constructor(private val id: String, private val receipt: JsonObject,
        val optimizedDirectory: File) : Closeable {
        override fun close(): Unit = synchronized(lock) {
            if (active[id] !== this) return@synchronized
            try {
                require(read(id) == receipt) { "Native load receipt changed; recovery retained" }
                AtomicFile(marker(id)).delete()
            } finally { active.remove(id) }
        }
        override fun toString() = "NativeRuntimeLoad"
    }

    /** Called immediately before class loading, only after exact-code consent and authority checks. */
    fun begin(packageKey: String, artifact: NativeExtensionArtifact): Load = synchronized(lock) {
        directories()
        val id = identity(packageKey, artifact)
        check(id !in active && read(id) == null) { "Interrupted native load requires explicit cache recovery" }
        val entries = requireNotNull(root.listFiles())
        require(entries.size < 256 && entries.all { owned(root, it) && it.isFile && it.length() <= 4096 }) { "Native recovery receipt limit" }
        val receipt = payload(packageKey, artifact, UUID.randomUUID().toString())
        val bytes = extensionCanonical(receipt); require(bytes.size <= 4096)
        val atomic = AtomicFile(marker(id)); val output = atomic.startWrite()
        try { output.write(bytes); atomic.finishWrite(output) }
        catch (failure: Throwable) { atomic.failWrite(output); throw failure }
        val optimized = File(caches, id)
        check(owned(caches, optimized) && (optimized.isDirectory || optimized.mkdirs())) { "Native optimized cache unavailable" }
        Load(id, receipt, optimized).also { active[id] = it }
    }

    /** User-initiated retry clears only this package/artifact/host/ABI's cache, never source bytes. */
    fun recover(packageKey: String, artifact: NativeExtensionArtifact): Boolean = synchronized(lock) {
        directories(); val id = identity(packageKey, artifact)
        check(id !in active) { "Native load is still active" }
        val receipt = read(id) ?: return@synchronized false
        require(receipt == payload(packageKey, artifact, receipt.getValue("nonce").extensionString(36))) { "Native recovery receipt differs" }
        val cache = File(caches, id)
        val ownedFiles = mutableListOf<File>()
        var bytes = 0L
        fun visit(file: File, parent: File, depth: Int) {
            require(depth <= 8 && owned(parent, file) && ownedFiles.size < 1024) { "Unknown optimized cache preserved" }
            ownedFiles += file
            if (file.isDirectory) requireNotNull(file.listFiles()).forEach { visit(it, file, depth + 1) }
            else { require(file.isFile); bytes += file.length(); require(bytes <= 128L * 1024 * 1024) { "Optimized cache recovery limit" } }
        }
        if (cache.exists()) visit(cache, caches, 0)
        // Validate the whole tree before deleting anything; refuse links and foreign paths.
        ownedFiles.asReversed().forEach { check(it.delete()) { "Native optimized cache recovery failed" } }
        AtomicFile(marker(id)).delete()
        true
    }

    private fun identity(packageKey: String, artifact: NativeExtensionArtifact): String {
        require(EXTENSION_HASH.matches(packageKey))
        return extensionSha256(extensionCanonical(payload(packageKey, artifact, "identity")))
    }
    private fun payload(packageKey: String, artifact: NativeExtensionArtifact, nonce: String) = buildJsonObject {
        put("schema", 1); put("package", packageKey); put("artifact", artifact.sha256); put("bytes", artifact.bytes)
        put("host", hostBuild); put("abi", abi); put("nonce", nonce)
    }
    private fun marker(id: String) = File(root, "$id.json").also { require(owned(root, it)) }
    private fun read(id: String): JsonObject? {
        val atomic = AtomicFile(marker(id))
        // AtomicFile restores an interrupted replacement from its own backup before reading.
        if (!atomic.baseFile.exists() && !File(atomic.baseFile.path + ".bak").exists()) return null
        return atomic.openRead().use {
            val buffer = ByteArray(4097)
            var size = 0
            while (size < buffer.size) {
                val count = it.read(buffer, size, buffer.size - size)
                if (count == -1) break
                require(count > 0); size += count
            }
            require(size <= 4096)
            val bytes = buffer.copyOf(size)
            extensionJson(bytes, 4096).also { value ->
                value.fields("schema", "package", "artifact", "bytes", "host", "abi", "nonce")
                value.getValue("schema").extensionInteger(1, 1)
            }
        }
    }
    private fun directories() {
        for (directory in listOf(root, caches)) check(directory.canonicalFile == directory && (directory.isDirectory || directory.mkdirs())) { "Native recovery storage unavailable" }
    }
    private fun owned(parent: File, file: File) = file.absoluteFile.parentFile == parent && file.canonicalFile == file.absoluteFile
    private companion object {
        val lock = Any()
        // The hash includes package, exact bytes, host build and ABI. No profile/private data.
        val active = mutableMapOf<String, NativeRuntimeRecovery.Load>()
    }
}
