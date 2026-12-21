package com.anilili.data.extensions

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.ZipFile
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ensureActive

/** Shared immutable archive preflight. Read one bounded manifest; never extract or load code. */
internal fun readNativeArchiveManifest(file: File, artifact: NativeExtensionArtifact, entryName: String,
    manifestLimit: Int, operation: CoroutineContext, requiredEntries: Set<String> = emptySet()): ByteArray {
    require(manifestLimit in 1..1024 * 1024)
    val entries = boundedNativeArchiveDirectory(file)
    return ZipFile(file).use { archive ->
        val names = hashSetOf<String>()
        var manifest: ByteArray? = null
        var count = 0
        var unpacked = 0L
        val rows = archive.entries()
        while (rows.hasMoreElements()) {
            operation.ensureActive()
            val row = rows.nextElement()
            require(++count <= entries) { "Native archive entry limit" }
            require(row.size in 0..MAX_NATIVE_EXTENSION_BYTES && row.compressedSize in 0..artifact.bytes) { "Native archive entry byte limit" }
            unpacked += row.size
            require(unpacked <= 128L * 1024 * 1024) { "Native archive expanded byte limit" }
            val name = row.name
            require(name.length in 1..2048 && name.none { it < ' ' || it == '\u007f' || it == '\\' }
                && !name.startsWith('/') && ':' !in name && name.split('/').none { it == ".." || it == "." }
                && names.add(name)) { "Invalid or duplicate native archive entry" }
            if (name in requiredEntries) require(!row.isDirectory && row.size > 0) { "Native archive required entry is empty" }
            if (name == entryName) {
                require(!row.isDirectory && row.size in 1..manifestLimit.toLong()) { "Native manifest byte limit" }
                manifest = archive.getInputStream(row).use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(4096)
                    while (true) {
                        operation.ensureActive()
                        val n = input.read(buffer, 0, minOf(buffer.size, manifestLimit - output.size() + 1))
                        if (n == -1) break
                        require(n > 0 && n <= manifestLimit - output.size()) { "Native manifest byte limit" }
                        output.write(buffer, 0, n)
                    }
                    output.toByteArray().also { require(it.size.toLong() == row.size) { "Damaged native manifest" } }
                }
            }
        }
        require(count == entries) { "Damaged native archive directory" }
        require(requiredEntries.all { it in names }) { "Native archive required entry is missing" }
        operation.ensureActive()
        requireNotNull(manifest) { "Native manifest is missing" }
    }
}

/** Bound ZIP metadata before ZipFile allocates its central-directory index. */
private fun boundedNativeArchiveDirectory(file: File): Int = RandomAccessFile(file, "r").use { input ->
    require(input.length() >= 22) { "Invalid native archive" }
    val tail = ByteArray(minOf(input.length(), 65_557L).toInt())
    val start = input.length() - tail.size
    input.seek(start); input.readFully(tail)
    fun short(at: Int): Int = (tail[at].toInt() and 255) or ((tail[at + 1].toInt() and 255) shl 8)
    fun uint(at: Int): Long = short(at).toLong() or (short(at + 2).toLong() shl 16)
    val end = (tail.size - 22 downTo 0).firstOrNull { at ->
        uint(at) == 0x06054b50L && at + 22 + short(at + 20) == tail.size
    } ?: error("Native archive directory is missing")
    val entries = short(end + 10)
    val size = uint(end + 12)
    val offset = uint(end + 16)
    require(short(end + 4) == 0 && short(end + 6) == 0 && short(end + 8) == entries
        && entries in 1..10_000 && size in 1..(2 * 1024 * 1024L)
        && offset + size == start + end) { "Unsupported or oversized native archive directory" }
    entries
}
