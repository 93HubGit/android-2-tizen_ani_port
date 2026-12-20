/*
 * Copyright 2015 Javier Tomás
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy at http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software distributed
 * under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR
 * CONDITIONS OF ANY KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations under the License.
 * Adapted from the pinned Mihon extension loader; see PREDECESSOR.json.
 */
package com.anilili.data.extensions

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.xmlpull.v1.XmlPullParser

/** Version tuples cannot round a future1.10 ABI into1.1. Only the imported1.6 API is admitted. */
internal data class MihonLibraryVersion(val major: Int, val minor: Int) {
    val supported get() = major == 1 && minor == 6
    override fun toString() = "$major.$minor"
    companion object {
        fun parse(raw: String): MihonLibraryVersion {
            require(raw.length <= 32 && Regex("(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)").matches(raw)) { "Invalid Comics library version" }
            val parts = raw.split('.')
            return MihonLibraryVersion(parts[0].toInt(), parts[1].toInt())
        }
    }
}

/** Output of Android's package/manifest reader. This is metadata, not code consent. */
internal class MihonApkMetadata(val packageName: String, val versionCode: Long, val versionName: String,
    val libraryOverride: String?, val extensionFeature: Boolean, val classes: String, val nsfw: Int?,
    val minSdk: Int, val maxSdk: Int?, val signers: List<String>) {
    override fun toString() = "MihonApkMetadata"
}

internal class MihonArchive(val artifact: NativeExtensionArtifact, val packageName: String, val versionCode: Int,
    val versionName: String, val library: MihonLibraryVersion, classes: List<String>, val adult: Boolean?,
    val minSdk: Int, val maxSdk: Int?, signers: List<String>) {
    val classes = classes.toList()
    val signers = signers.toList()
    init {
        require(packageName.length in 1..255 && Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+").matches(packageName))
        require(versionCode > 0 && versionName.length in 1..128 && versionName.none { it < ' ' || it == '\u007f' })
        require(library.supported)
        require(classes.size in 1..128 && classes.distinct().size == classes.size && classes.all {
            it.length in 1..512 && Regex("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*").matches(it)
        })
        require(minSdk in 1..10_000 && (maxSdk == null || maxSdk in minSdk..10_000))
        require(signers.size in 1..8 && signers.distinct().size == signers.size && signers.all(EXTENSION_HASH::matches))
    }
    val fingerprint get() = extensionSha256(extensionCanonical(buildJsonObject {
        put("sha256", artifact.sha256); put("bytes", artifact.bytes); put("package", packageName)
        put("code", versionCode); put("version", versionName); put("library", library.toString())
        put("classes", JsonArray(classes.map(::JsonPrimitive))); put("adult", adult)
        put("minSdk", minSdk); put("maxSdk", maxSdk?.let(::JsonPrimitive) ?: JsonNull)
        put("signers", JsonArray(signers.sorted().map(::JsonPrimitive)))
    }))
    override fun toString() = "MihonArchive"
}

/** Persist exactly the reviewed immutable metadata; restoring it never grants code consent. */
internal object MihonArchiveCodec {
    fun encode(value: MihonArchive) = buildJsonObject {
        put("bytes", value.artifact.bytes); put("sha256", value.artifact.sha256); put("package", value.packageName)
        put("versionCode", value.versionCode); put("versionName", value.versionName); put("library", value.library.toString())
        put("classes", JsonArray(value.classes.map(::JsonPrimitive))); put("adult", value.adult)
        put("minSdk", value.minSdk); put("maxSdk", value.maxSdk?.let(::JsonPrimitive) ?: JsonNull)
        put("signers", JsonArray(value.signers.map(::JsonPrimitive)))
    }
    fun decode(value: JsonObject): MihonArchive {
        value.fields("bytes", "sha256", "package", "versionCode", "versionName", "library", "classes", "adult", "minSdk", "maxSdk", "signers")
        val adult = value.getValue("adult").let { raw ->
            if (raw == JsonNull) null else requireNotNull((raw as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull)
        }
        return MihonArchive(NativeExtensionArtifact(value.getValue("bytes").extensionInteger(1, MAX_NATIVE_EXTENSION_BYTES),
            value.getValue("sha256").extensionString(64, EXTENSION_HASH)), value.getValue("package").extensionString(255),
            value.getValue("versionCode").extensionInteger(1, Int.MAX_VALUE.toLong()).toInt(), value.getValue("versionName").extensionString(128),
            MihonLibraryVersion.parse(value.getValue("library").extensionString(32)), value.getValue("classes").extensionStrings(128, 1, 512),
            adult, value.getValue("minSdk").extensionInteger(1, 10_000).toInt(), value.getValue("maxSdk").let {
                if (it == JsonNull) null else it.extensionInteger(1, 10_000).toInt()
            }, value.getValue("signers").extensionStrings(8, 1, 64))
    }
}

/** No DEX/class loading during review; the shared file owner verifies immutable bytes first. */
internal class MihonArchiveInspector(context: Context,
    private val metadata: (File) -> MihonApkMetadata = { readMihonApkMetadata(context, it) },
    private val sdk: Int = Build.VERSION.SDK_INT,
) {
    suspend fun staged(files: NativeExtensionFiles, stage: NativeExtensionFiles.Staged, offer: MihonExtensionOffer): MihonArchive =
        withContext(Dispatchers.IO) {
            val operation = currentCoroutineContext()
            files.withVerifiedStaging(stage) { file ->
                readNativeArchiveManifest(file, stage.artifact, "AndroidManifest.xml", 512 * 1024, operation, setOf("classes.dex"))
                operation.ensureActive()
                checked(stage.artifact, metadata(file), offer).also { operation.ensureActive() }
            }
        }

    suspend fun installed(files: NativeExtensionFiles, expected: MihonArchive, offer: MihonExtensionOffer): MihonArchive =
        installed(files, expected).also {
            require(it.packageName == offer.packageName && it.versionCode == offer.versionCode && it.versionName == offer.versionName
                && it.library.toString() == offer.declaredLibrary) { "Comics APK identity/version differs from its offer" }
        }

    /** Retained immutable code can be rediscovered or rolled back without an online repository. */
    suspend fun installed(files: NativeExtensionFiles, expected: MihonArchive): MihonArchive =
        withContext(Dispatchers.IO) {
            val operation = currentCoroutineContext()
            files.pin(expected.artifact).use { code ->
                readNativeArchiveManifest(code.file, expected.artifact, "AndroidManifest.xml", 512 * 1024, operation, setOf("classes.dex"))
                checked(expected.artifact, metadata(code.file), expected.packageName, expected.versionCode,
                    expected.versionName, expected.library.toString()).also {
                    require(it.fingerprint == expected.fingerprint) { "Comics APK metadata differs from the reviewed package" }
                    operation.ensureActive()
                }
            }
        }

    private fun checked(artifact: NativeExtensionArtifact, data: MihonApkMetadata, offer: MihonExtensionOffer): MihonArchive =
        checked(artifact, data, offer.packageName, offer.versionCode, offer.versionName, offer.declaredLibrary)

    private fun checked(artifact: NativeExtensionArtifact, data: MihonApkMetadata, packageName: String, versionCode: Int,
        versionName: String, declaredLibrary: String): MihonArchive {
        require(data.extensionFeature && data.packageName == packageName && data.versionCode == versionCode.toLong()
            && data.versionName == versionName) { "Comics APK identity/version differs from its offer" }
        require(data.versionName.length in 1..128 && data.versionName.none { it < ' ' || it == '\u007f' })
        val parts = data.versionName.split('.')
        require(data.libraryOverride != null || parts.size >= 3) { "Comics APK has no declared library version" }
        val library = MihonLibraryVersion.parse(data.libraryOverride ?: parts.take(2).joinToString("."))
        require(library.toString() == declaredLibrary && library.supported) { "Comics APK requires an unsupported library API" }
        require(data.minSdk in 1..10_000 && (data.maxSdk == null || data.maxSdk in data.minSdk..10_000)) { "Invalid Comics APK Android requirement" }
        require(sdk >= data.minSdk && (data.maxSdk == null || sdk <= data.maxSdk)) { "Comics APK does not support this Android version" }
        require(data.classes.length in 1..32768)
        val classes = data.classes.split(';').map(String::trim).filter(String::isNotBlank).map { raw ->
            (if (raw.startsWith('.')) data.packageName + raw else raw).also {
                require(it.length in 1..512 && Regex("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*").matches(it)) { "Invalid Comics APK source class" }
            }
        }
        require(classes.size in 1..128 && classes.distinct().size == classes.size) { "Invalid Comics APK class declarations" }
        require(data.nsfw == null || data.nsfw in 0..1) { "Invalid Comics APK content flag" }
        require(data.signers.size in 1..8 && data.signers.distinct().size == data.signers.size && data.signers.all(EXTENSION_HASH::matches)) {
            "Comics APK signing certificate metadata is unavailable"
        }
        return MihonArchive(artifact, data.packageName, versionCode, data.versionName, library, classes,
            data.nsfw?.let { it == 1 }, data.minSdk, data.maxSdk, data.signers)
    }
}

@Suppress("DEPRECATION")
private fun readMihonApkMetadata(context: Context, file: File): MihonApkMetadata {
    val manager = context.packageManager
    val signatureFlag = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    val info = requireNotNull(manager.getPackageArchiveInfo(file.path,
        PackageManager.GET_META_DATA or PackageManager.GET_CONFIGURATIONS or signatureFlag)) {
        "Comics APK metadata could not be read on this Android version"
    }
    val app = requireNotNull(info.applicationInfo) { "Comics APK application metadata is missing" }
    app.sourceDir = file.path; app.publicSourceDir = file.path
    val resources = manager.getResourcesForApplication(app)
    var minSdk = 1
    var maxSdk: Int? = null
    resources.assets.openXmlResourceParser("AndroidManifest.xml").use { manifest ->
        var events = 0
        while (manifest.eventType != XmlPullParser.END_DOCUMENT) {
            require(++events <= 100_000) { "Comics APK manifest complexity limit" }
            if (manifest.eventType == XmlPullParser.START_TAG) when (manifest.name) {
                "manifest" -> require(manifest.getAttributeValue(null, "package") == info.packageName) { "Comics APK manifest identity changed" }
                "uses-sdk" -> {
                    val namespace = "http://schemas.android.com/apk/res/android"
                    minSdk = if (manifest.getAttributeValue(namespace, "minSdkVersion") == null) 1
                        else manifest.getAttributeIntValue(namespace, "minSdkVersion", -1)
                    maxSdk = if (manifest.getAttributeValue(namespace, "maxSdkVersion") == null) null
                        else manifest.getAttributeIntValue(namespace, "maxSdkVersion", -1)
                }
            }
            manifest.next()
        }
    }
    val signers = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
    val meta = app.metaData
    val nsfwValue = meta?.get("tachiyomi.extension.nsfw")
    require(nsfwValue == null || nsfwValue is Int || nsfwValue is Boolean) { "Invalid Comics APK content metadata" }
    val nsfw = when (nsfwValue) { is Boolean -> if (nsfwValue) 1 else 0; is Int -> nsfwValue; else -> null }
    return MihonApkMetadata(info.packageName, if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong(),
        requireNotNull(info.versionName), meta?.get("tachiyomix.extensionLib")?.toString()?.takeUnless { it == "0" || it == "0.0" },
        info.reqFeatures?.any { it.name == "tachiyomi.extension" } == true,
        meta?.getString("tachiyomi.extension.class").orEmpty(), nsfw,
        minSdk, maxSdk, signers.orEmpty().map { extensionSha256(it.toByteArray()) })
}
