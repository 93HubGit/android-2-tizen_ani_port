package com.anilili.data.extensions

import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

private const val MAX_PLUGIN_MANIFEST_BYTES = 32 * 1024
private val PLUGIN_CLASS = Regex("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+")

internal class CloudStreamArchive private constructor(
    val artifact: NativeExtensionArtifact,
    val pluginClassName: String,
    val pluginVersion: Int?,
    val requiresResources: Boolean,
) {
    override fun toString(): String = "CloudStreamArchive"

    companion object {
        /** Inspection never instantiates code and never grants permission to execute it. */
        suspend fun inspect(files: NativeExtensionFiles, artifact: NativeExtensionArtifact,
            expectedClass: String, expectedVersion: Int?): CloudStreamArchive = withContext(Dispatchers.IO) {
            require(expectedClass.length <= 512 && PLUGIN_CLASS.matches(expectedClass) && (expectedVersion == null || expectedVersion >= -1))
            val operation = currentCoroutineContext()
            files.pin(artifact).use { code ->
                read(code.file, artifact, operation).also {
                    require(it.pluginClassName == expectedClass && it.pluginVersion == expectedVersion) { "Native manifest differs from the reviewed package" }
                }
            }
        }

        /** Parse unreviewed staged metadata for the approval screen, without publishing code. */
        suspend fun inspectStaged(files: NativeExtensionFiles, staged: NativeExtensionFiles.Staged): CloudStreamArchive =
            withContext(Dispatchers.IO) {
                val operation = currentCoroutineContext()
                files.withVerifiedStaging(staged) { file -> read(file, staged.artifact, operation) }
            }

        private fun read(file: File, artifact: NativeExtensionArtifact, operation: CoroutineContext): CloudStreamArchive {
            val value = extensionJson(readNativeArchiveManifest(file, artifact, "manifest.json", MAX_PLUGIN_MANIFEST_BYTES, operation), MAX_PLUGIN_MANIFEST_BYTES)
            val className = value.getValue("pluginClassName").extensionString(512, PLUGIN_CLASS)
            // Native archives may omit a version or declare the legacy -1 sentinel. Their
            // reviewed code hash/lifecycle remains authoritative; never invent version1.
            val version = (value["version"] as? JsonPrimitive)?.takeIf {
                Regex("-?(?:0|[1-9][0-9]*)").matches(it.content)
            }?.longOrNull?.takeIf { it in -1..Int.MAX_VALUE.toLong() }?.toInt()
            val resources = value.sourceBoolean("requiresResources") ?: false
            operation.ensureActive()
            return CloudStreamArchive(artifact, className, version, resources)
        }
    }
}
