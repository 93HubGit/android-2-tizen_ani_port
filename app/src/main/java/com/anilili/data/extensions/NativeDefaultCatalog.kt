package com.anilili.data.extensions

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** Shipped release authority, never downloaded from a repository, backup or source settings. */
internal class NativeDefaultCatalog private constructor(val sha256: String, entries: List<NativeDefaultEntry>, videos: List<NativeVideoDefaultEntry>) {
    val entries = entries.toList()
    val videoEntries = videos.toList()
    val allEntries: List<NativeReleaseDefault> = this.entries + videoEntries
    fun requireEntry(entry: NativeReleaseDefault) {
        require(allEntries.any { it === entry }) { "Native package is not a shipped release default" }
    }
    companion object {
        private const val LIMIT = 256 * 1024
        suspend fun load(context: Context): NativeDefaultCatalog = withContext(Dispatchers.IO) {
            context.assets.open("extensions/native-defaults.json").use { parse(it.readBytesBounded(LIMIT)) }
        }
        internal fun parse(bytes: ByteArray): NativeDefaultCatalog {
            val root = extensionJson(bytes, LIMIT)
            root.fields(*(listOf("format", "provenance", "packages") + if ("videoPackages" in root) listOf("videoPackages") else emptyList()).toTypedArray())
            require(root.getValue("format").extensionString(64) == "anilife.native-defaults.v1")
            // Provenance is public release evidence, not a mutable approval source.
            require(extensionCanonical(root.getValue("provenance")).size <= 8192)
            val entries = root.getValue("packages").extensionArray(32).map { raw ->
                val row = raw.extensionObject().also { it.fields("offer", "archive") }
                NativeDefaultEntry(MihonRepositoryCodec.offer(row.getValue("offer").extensionObject()),
                    MihonArchiveCodec.decode(row.getValue("archive").extensionObject()))
            }
            val videos = root["videoPackages"]?.extensionArray(32)?.map { NativeVideoDefaultEntry.parse(it.extensionObject()) }.orEmpty()
            val all: List<NativeReleaseDefault> = entries + videos
            require(all.size in 1..32 && all.map { it.code.packageKey }.distinct().size == all.size)
            return NativeDefaultCatalog(extensionSha256(extensionCanonical(root)), entries, videos)
        }
    }
}

internal sealed interface NativeReleaseDefault {
    val code: NativePackageCode
    val offerProof: JsonObject
    fun compatible(sdk: Int): Boolean
    fun requireCode(actual: NativePackageCode) {
        require(code.snapshotSha256 == actual.snapshotSha256) { "Native default differs from the exact reviewed release package" }
    }
}

internal class NativeDefaultEntry internal constructor(val offer: MihonExtensionOffer, val archive: MihonArchive) : NativeReleaseDefault {
    override val code = NativePackageCode(offer.repositoryUrl, archive.packageName, true, archive.artifact,
        archive.classes.first(), archive.versionCode, true, archive)
    init {
        require(offer.packageName == archive.packageName && offer.versionCode == archive.versionCode
            && offer.versionName == archive.versionName && offer.declaredLibrary == archive.library.toString())
        require(offer.sources.size <= 128)
    }
    override val offerProof get() = MihonRepositoryCodec.offer(offer)
    override fun compatible(sdk: Int) = sdk >= archive.minSdk && (archive.maxSdk == null || sdk <= archive.maxSdk)
}

/** Carries the original worker's choices into every existing review/consent/publication check. */
internal class NativeDefaultApproval(val catalog: NativeDefaultCatalog, val entry: NativeReleaseDefault,
    val repositoryLifecycle: Long, private val requireCurrent: () -> Unit) {
    fun check(code: NativePackageCode) { requireCurrent(); catalog.requireEntry(entry); entry.requireCode(code) }
}

/** Display hint only. Unknown offers still require actual APK review; names confer no compatibility. */
internal fun mihonOfferIncompatibility(offer: MihonExtensionOffer, sdk: Int, defaults: NativeDefaultCatalog?): String? {
    val supported = try { MihonLibraryVersion.parse(offer.declaredLibrary).supported } catch (_: IllegalArgumentException) { false }
    if (!supported) return "Source API ${offer.declaredLibrary} is not supported."
    val pinned = defaults?.entries?.singleOrNull { it.offer.offerKey == offer.offerKey
        && it.offer.downloadUrl == offer.downloadUrl && it.offer.versionCode == offer.versionCode
        && it.offer.versionName == offer.versionName && it.offer.declaredLibrary == offer.declaredLibrary } ?: return null
    return when {
        sdk < pinned.archive.minSdk -> "Requires Android API ${pinned.archive.minSdk} or newer."
        pinned.archive.maxSdk != null && sdk > pinned.archive.maxSdk -> "Supports Android API ${pinned.archive.maxSdk} or earlier."
        else -> null
    }
}

private fun java.io.InputStream.readBytesBounded(limit: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) return output.toByteArray()
        require(output.size() + count <= limit) { "Native default manifest byte limit" }
        output.write(buffer, 0, count)
    }
}
