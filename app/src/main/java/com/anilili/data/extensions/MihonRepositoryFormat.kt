package com.anilili.data.extensions

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Public repository declarations only; neither the feed's key nor an APK URL grants execution. */
internal class MihonRepositoryCatalog(
    val url: String,
    val name: String?,
    val metadataSha256: String,
    offers: List<MihonExtensionOffer>,
) {
    val offers = offers.toList()
    init {
        require(MihonRepositoryFormat.repositoryUrl(url) == url && EXTENSION_HASH.matches(metadataSha256))
        require(name == null || name.isNotBlank() && name.codePointCount(0, name.length) <= 256
            && name.none { it < ' ' || it == '\u007f' } && Charsets.UTF_8.newEncoder().canEncode(name))
        require(offers.size <= 5000 && offers.map { it.offerKey }.distinct().size == offers.size
            && offers.all { it.repositoryUrl == url } && offers.sumOf { it.sources.size } <= 20_000)
    }
    override fun toString() = "MihonRepositoryCatalog"
}

internal class MihonSourceOffer(val id: String, val name: String, val language: String, val homeUrlSha256: String?) {
    // A collision is a review group, not permission to merge publishers or transfer saved bindings.
    val collisionKey = mihonIdentity("mihon-source-collision-v1", id, language)
    init { MihonRepositoryFormat.validateSource(this) }
    override fun toString() = "MihonSourceOffer"
}

internal class MihonExtensionOffer(
    val repositoryUrl: String,
    val packageName: String,
    val name: String,
    val versionCode: Int,
    val versionName: String,
    val declaredLibrary: String,
    val downloadUrl: String,
    val iconUrl: String?,
    val visibility: String,
    val metadataSha256: String,
    sources: List<MihonSourceOffer>,
) {
    val sources = sources.toList()
    val packageKey = mihonPackageKey(repositoryUrl, packageName)
    val offerKey = mihonIdentity("mihon-offer-v1", packageKey, metadataSha256)
    init { MihonRepositoryFormat.validateOffer(this) }
    override fun toString() = "MihonExtensionOffer"
}

private fun mihonIdentity(vararg values: String) = extensionSha256(extensionCanonical(JsonArray(values.map(::JsonPrimitive))))
internal fun mihonPackageKey(repositoryUrl: String, packageName: String) = mihonIdentity("mihon-package-v1", repositoryUrl, packageName)

/** Legacy Tachiyomi arrays and current Keiyoushi envelopes share one bounded, non-executing intake. */
internal object MihonRepositoryFormat {
    const val MAX_METADATA = 4 * 1024 * 1024
    private val packagePattern = Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")
    private val integerPattern = Regex("-?(?:0|[1-9][0-9]*)")
    private val libraryPattern = Regex("(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)")
    private val apkPattern = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,254}\\.apk")

    fun repositoryUrl(address: String): String = CloudStreamRepositoryFormat.repositoryUrl(address)

    internal fun validateSource(value: MihonSourceOffer) {
        require(value.id.toLongOrNull()?.takeIf { it != 0L }?.toString() == value.id) { "Invalid Comics source ID" }
        label(value.name, 256); label(value.language, 32)
        require(value.homeUrlSha256 == null || EXTENSION_HASH.matches(value.homeUrlSha256))
    }

    internal fun validateOffer(value: MihonExtensionOffer) {
        require(repositoryUrl(value.repositoryUrl) == value.repositoryUrl)
        require(value.packageName.length <= 255 && packagePattern.matches(value.packageName))
        label(value.name, 256); label(value.versionName, 128)
        require(value.versionCode > 0 && value.declaredLibrary.length <= 32 && libraryPattern.matches(value.declaredLibrary))
        require(publicUrl(value.downloadUrl) == value.downloadUrl && (value.iconUrl == null || publicUrl(value.iconUrl) == value.iconUrl))
        require(value.visibility in setOf("general", "adult", "unknown-conservative") && EXTENSION_HASH.matches(value.metadataSha256))
        require(value.sources.size in 1..256 && value.sources.map { it.id }.distinct().size == value.sources.size)
    }

    private fun label(value: String, maximum: Int) {
        require(value.isNotBlank() && value.codePointCount(0, value.length) <= maximum
            && value.none { it < ' ' || it == '\u007f' } && Charsets.UTF_8.newEncoder().canEncode(value))
    }

    suspend fun catalog(address: String, bytes: ByteArray): MihonRepositoryCatalog = withContext(Dispatchers.Default) {
        val url = repositoryUrl(address)
        require(bytes.size in 1..MAX_METADATA) { "Comics repository metadata byte limit" }
        // Framing keeps duplicate-key, UTF-8, trailing-data and complexity checks for either root type.
        val prefix = "{\"value\":".toByteArray()
        val framed = ByteArray(prefix.size + bytes.size + 1)
        prefix.copyInto(framed)
        bytes.copyInto(framed, prefix.size)
        framed[framed.lastIndex] = '}'.code.toByte()
        val root = extensionJson(framed, MAX_METADATA + prefix.size + 1).also { it.fields("value") }.getValue("value")
        val modern = root is JsonObject
        val rows = if (modern) root.extensionObject().getValue("extensionList").extensionObject().getValue("extensions") else root
        val offers = rows.extensionArray(5000).map { raw ->
            val row = raw.extensionObject()
            val resources = if (modern) row.getValue("resources").extensionObject() else null
            val packageName = requiredText(row, if (modern) "packageName" else "pkg", 255)
            require(packagePattern.matches(packageName)) { "Invalid Comics package name" }
            val version = requiredText(row, if (modern) "versionName" else "version", 128)
            val library = if (modern) requiredText(row, "extensionLib", 32) else version.split('.').take(2).joinToString(".")
            require(libraryPattern.matches(library)) { "Invalid Comics library declaration" }
            // Retain future ABI declarations without claiming that the runtime supports them.
            val download = if (modern) publicUrl(requiredText(requireNotNull(resources), "apkUrl", 8192)) else {
                val file = requiredText(row, "apk", 259)
                require(apkPattern.matches(file) && !file.contains("..")) { "Invalid Comics APK filename" }
                publicUrl(requireNotNull(url.toHttpUrlOrNull()).resolve("apk/$file")!!.toString())
            }
            val sources = row.getValue("sources").extensionArray(256, 1).map { entry ->
                val source = entry.extensionObject()
                val id = decimal(source.getValue("id"), signed = true)
                require(id != "0") { "Invalid Comics source ID" }
                val home = optionalText(source, if (modern) "homeUrl" else "baseUrl", 8192)
                MihonSourceOffer(id, requiredText(source, "name", 256), requiredText(source, if (modern) "language" else "lang", 32),
                    home?.let { extensionSha256(it.toByteArray(Charsets.UTF_8)) })
            }
            // A repeated source ID is ambiguous within one APK, even if its display name differs.
            require(sources.map { it.id }.distinct().size == sources.size) { "Duplicate Comics source ID" }
            val visibility = if (modern) when (optionalText(row, "contentWarning", 64)) {
                "CONTENT_WARNING_SAFE" -> "general"
                "CONTENT_WARNING_NSFW" -> "adult"
                else -> "unknown-conservative"
            } else when (row["nsfw"]?.let { decimal(it, signed = false) }) {
                "1" -> "adult"
                "0", null -> "unknown-conservative"
                else -> error("Invalid Comics content warning")
            }
            MihonExtensionOffer(url, packageName, requiredText(row, "name", 256),
                decimal(row.getValue(if (modern) "versionCode" else "code"), signed = false).toLong().also {
                    require(it in 1..Int.MAX_VALUE.toLong()) { "Invalid Comics version code" }
                }.toInt(), version, library, download,
                resources?.let { optionalText(it, "iconUrl", 8192) }?.let(::publicUrl), visibility,
                extensionSha256(extensionCanonical(row)), sources)
        }.distinctBy { it.offerKey }
        require(offers.sumOf { it.sources.size } <= 20_000) { "Comics source inventory limit" }
        MihonRepositoryCatalog(url, if (modern) optionalText(root.extensionObject(), "name", 256) else null,
            extensionSha256(extensionCanonical(root)), offers)
    }

    private fun decimal(value: JsonElement, signed: Boolean): String {
        val raw = (value as? JsonPrimitive)?.content ?: error("Invalid Comics integer")
        require(integerPattern.matches(raw) && raw != "-0") { "Invalid Comics integer" }
        val parsed = raw.toLongOrNull() ?: error("Comics integer outside bounds")
        require(signed || parsed >= 0) { "Invalid Comics integer" }
        return raw
    }

    private fun requiredText(row: JsonObject, key: String, limit: Int) = requireNotNull(optionalText(row, key, limit)) { "Missing Comics metadata" }
    private fun optionalText(row: JsonObject, key: String, limit: Int): String? = row[key]?.takeUnless { it == JsonNull }?.extensionString(limit)?.also {
        require(it.isNotBlank() && it.none { c -> c < ' ' || c == '\u007f' }) { "Invalid Comics metadata text" }
    }

    private fun publicUrl(raw: String): String {
        require(raw.length in 1..8192 && raw.none { it <= ' ' || it == '\\' || it == '\u007f' }) { "Invalid Comics resource URL" }
        val url = requireNotNull(raw.toHttpUrlOrNull()) { "Invalid Comics resource URL" }
        requireSourceUrl(url)
        return url.toString()
    }
}
