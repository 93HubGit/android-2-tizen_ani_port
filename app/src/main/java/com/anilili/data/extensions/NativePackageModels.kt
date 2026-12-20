package com.anilili.data.extensions

import com.anilili.data.model.MediaKind
import com.anilili.data.storage.validateLocalId
import kotlinx.serialization.json.*

/** A public code descriptor, not consent or an executable installation. */
internal class NativePackageCode(val repositoryUrl: String, val nativeId: String, val explicitIdentity: Boolean,
    val artifact: NativeExtensionArtifact, val entryClass: String, val nativeVersion: Int?, val requiresResources: Boolean,
    val mihonArchive: MihonArchive? = null) {
    val engine = if (mihonArchive == null) "cloudstream" else "mihon"
    val packageKey = if (mihonArchive == null) cloudStreamPackageKey(repositoryUrl, nativeId) else mihonPackageKey(repositoryUrl, nativeId)
    val snapshotSha256: String get() = extensionSha256(extensionCanonical(NativePackageCodec.code(this)))
    init {
        require(CloudStreamRepositoryFormat.repositoryUrl(repositoryUrl) == repositoryUrl)
        nativeLabel(nativeId, if (mihonArchive == null) 128 else 255); nativeClass(entryClass)
        require(nativeVersion == null || nativeVersion >= -1)
        mihonArchive?.let {
            require(explicitIdentity && nativeId == it.packageName && artifact == it.artifact && nativeVersion == it.versionCode
                && entryClass == it.classes.first() && requiresResources)
        }
    }
    override fun toString() = "NativePackageCode"
}

/** Exact execution selector. Private/configured main URLs never enter public source metadata. */
internal sealed interface NativeSourceSelector {
    val engine: String
    val className: String
    val name: String
    val fingerprint: String
}

internal class NativeCloudStreamSelector(override val className: String, override val name: String, val mainUrlSha256: String) : NativeSourceSelector {
    override val engine = "cloudstream"
    override val fingerprint: String get() = extensionSha256(extensionCanonical(JsonArray(listOf(className, name, mainUrlSha256).map(::JsonPrimitive))))
    init { nativeClass(className); nativeLabel(name, 128); require(EXTENSION_HASH.matches(mainUrlSha256)) }
    override fun toString() = "NativeCloudStreamSelector"
}

/** A factory entry and exact declared Long ID select an instance; names never merge sources. */
internal class NativeMihonSelector(val entryClass: String, override val className: String, override val name: String,
    val declaredId: String, val language: String) : NativeSourceSelector {
    override val engine = "mihon"
    override val fingerprint: String get() = extensionSha256(extensionCanonical(JsonArray(
        listOf(engine, entryClass, className, name, declaredId, language).map(::JsonPrimitive))))
    init {
        nativeClass(entryClass); nativeClass(className); nativeLabel(name, 256); nativeLabel(language, 32)
        require(declaredId.toLongOrNull()?.takeIf { it != 0L }?.toString() == declaredId)
    }
    override fun toString() = "NativeMihonSelector"
}

/** Each engine's portable identity is separate from its configured selector and code version. */
internal class NativeSourceDescription(val packageKey: String, val discriminator: String?, val selector: NativeSourceSelector,
    val nativeVersion: Int?, contentKinds: Set<MediaKind>, humanLanguages: List<String>,
    capabilities: Set<String>, override val visibility: String, val nativeVersionName: String? = null) : SourceDescriptor {
    override val contentKinds = contentKinds.toSet()
    override val humanLanguages = humanLanguages.toList()
    override val capabilities = capabilities.toSet()
    override val engine = selector.engine
    override val sourceId = extensionSha256(extensionCanonical(JsonArray(when (selector) {
        is NativeCloudStreamSelector -> listOf(engine, packageKey, selector.className, discriminator ?: "")
        is NativeMihonSelector -> listOf(engine, packageKey, selector.declaredId, selector.language)
    }.map(::JsonPrimitive))))
    override val identity = "$engine:$sourceId"
    override val name get() = selector.name
    override val version get() = nativeVersionName ?: nativeVersion?.takeIf { it >= 0 }?.toString() ?: "unknown"
    override val versionCode get() = nativeVersion?.toLong() ?: -1L
    val ownerKey: String get() = extensionSha256(extensionCanonical(JsonArray(listOf("native-source-owner-v1", packageKey, identity).map(::JsonPrimitive))))
    init {
        require(EXTENSION_HASH.matches(packageKey)); discriminator?.let { nativeLabel(it, 128) }
        require(nativeVersion == null || nativeVersion >= -1)
        val kinds = if (selector is NativeCloudStreamSelector) setOf(MediaKind.ANIME, MediaKind.MOVIE, MediaKind.TV) else setOf(MediaKind.MANGA, MediaKind.COMIC)
        require(contentKinds.isNotEmpty() && contentKinds.all { it in kinds })
        require(humanLanguages.size in 1..16 && humanLanguages.distinct().size == humanLanguages.size)
        humanLanguages.forEach { nativeLabel(it, if (selector is NativeMihonSelector) 32 else 16) }
        val supported = if (selector is NativeCloudStreamSelector) setOf("search", "detail", "episodes", "streams", "settings")
            else setOf("search", "detail", "chapters", "pages", "settings")
        require(capabilities.all { it in supported })
        when (selector) {
            is NativeCloudStreamSelector -> require(nativeVersionName == null && visibility in setOf("general", "adult"))
            is NativeMihonSelector -> {
                require(discriminator == null && nativeVersion != null && nativeVersion > 0 && humanLanguages == listOf(selector.language))
                nativeLabel(requireNotNull(nativeVersionName), 128)
                require(visibility in setOf("general", "adult", "unknown-conservative"))
            }
        }
    }
    override fun toString() = "NativeSourceDescription"
}

/** Configured bindings belong to the original profile, even though code versions are device-wide. */
internal class NativeProfileDiscovery(val profileId: String, val code: NativePackageCode, val configurationRevision: Long,
    sources: List<NativeSourceDescription>) {
    val sources = sources.toList()
    init {
        validateLocalId(profileId); require(configurationRevision in 0..MAX_EXTENSION_INTEGER)
        require(sources.size in 1..128 && sources.map { it.sourceId }.distinct().size == sources.size)
        require(sources.all { it.packageKey == code.packageKey && it.nativeVersion == code.nativeVersion && it.engine == code.engine })
        // A repeated class requires explicit stable discrimination; never choose a display-name fallback.
        sources.filter { it.selector is NativeCloudStreamSelector }.groupBy { it.selector.className }.values.forEach { sameClass ->
            if (sameClass.size > 1) require(sameClass.all { it.discriminator != null })
        }
        code.mihonArchive?.let { archive ->
            require(sources.all { source -> source.nativeVersionName == archive.versionName &&
                (source.selector as NativeMihonSelector).entryClass in archive.classes &&
                when (archive.adult) { true -> source.visibility == "adult"; false -> true; null -> source.visibility != "general" } })
            require(sources.map { (it.selector as NativeMihonSelector).declaredId }.distinct().size == sources.size)
        }
    }
    override fun toString() = "NativeProfileDiscovery"
}

internal object NativePackageCodec {
    fun code(value: NativePackageCode) = buildJsonObject {
        put("engine", value.engine); put("repository", value.repositoryUrl); put("nativeId", value.nativeId); put("explicitIdentity", value.explicitIdentity)
        put("bytes", value.artifact.bytes); put("sha256", value.artifact.sha256); put("entryClass", value.entryClass)
        put("nativeVersion", value.nativeVersion?.let(::JsonPrimitive) ?: JsonNull); put("resources", value.requiresResources)
        value.mihonArchive?.let { put("mihon", MihonArchiveCodec.encode(it)) }
    }
    fun code(value: JsonObject): NativePackageCode {
        val engine = value.getValue("engine").extensionString(32)
        require(engine in setOf("cloudstream", "mihon"))
        val fields = listOf("engine", "repository", "nativeId", "explicitIdentity", "bytes", "sha256", "entryClass", "nativeVersion", "resources")
        value.fields(*(fields + if (engine == "mihon") listOf("mihon") else emptyList()).toTypedArray())
        val archive = if (engine == "mihon") MihonArchiveCodec.decode(value.getValue("mihon").extensionObject()) else null
        return NativePackageCode(value.getValue("repository").extensionString(512), value.getValue("nativeId").extensionString(if (archive == null) 128 else 255),
            requireNotNull(value.sourceBoolean("explicitIdentity")), NativeExtensionArtifact(value.getValue("bytes").extensionInteger(1, MAX_NATIVE_EXTENSION_BYTES),
                value.getValue("sha256").extensionString(64, EXTENSION_HASH)), value.getValue("entryClass").extensionString(512), version(value.getValue("nativeVersion")),
            requireNotNull(value.sourceBoolean("resources")), archive)
    }
    fun source(value: NativeSourceDescription) = buildJsonObject {
        put("package", value.packageKey); put("discriminator", value.discriminator?.let(::JsonPrimitive) ?: JsonNull)
        put("class", value.selector.className); put("name", value.selector.name)
        when (val selector = value.selector) {
            is NativeCloudStreamSelector -> put("mainUrlSha256", selector.mainUrlSha256)
            is NativeMihonSelector -> {
                put("engine", "mihon"); put("entryClass", selector.entryClass); put("declaredId", selector.declaredId)
                put("language", selector.language); put("versionName", requireNotNull(value.nativeVersionName))
            }
        }
        put("nativeVersion", value.nativeVersion?.let(::JsonPrimitive) ?: JsonNull)
        put("kinds", JsonArray(value.contentKinds.map { it.name }.sorted().map(::JsonPrimitive)))
        put("languages", JsonArray(value.humanLanguages.map(::JsonPrimitive)))
        put("capabilities", JsonArray(value.capabilities.sorted().map(::JsonPrimitive))); put("visibility", value.visibility)
    }
    fun source(value: JsonObject): NativeSourceDescription {
        val engine = value["engine"]?.extensionString(32) ?: "cloudstream"
        require(engine in setOf("cloudstream", "mihon"))
        val fields = listOf("package", "discriminator", "class", "name", "nativeVersion", "kinds", "languages", "capabilities", "visibility")
        value.fields(*(fields + if (engine == "cloudstream") listOf("mainUrlSha256")
            else listOf("engine", "entryClass", "declaredId", "language", "versionName")).toTypedArray())
        val selector = if (engine == "cloudstream") NativeCloudStreamSelector(value.getValue("class").extensionString(512),
            value.getValue("name").extensionString(128), value.getValue("mainUrlSha256").extensionString(64, EXTENSION_HASH))
            else NativeMihonSelector(value.getValue("entryClass").extensionString(512), value.getValue("class").extensionString(512),
                value.getValue("name").extensionString(256), value.getValue("declaredId").extensionString(20), value.getValue("language").extensionString(32))
        return NativeSourceDescription(value.getValue("package").extensionString(64, EXTENSION_HASH), value.sourceText("discriminator", 128),
            selector,
            version(value.getValue("nativeVersion")), value.getValue("kinds").extensionStrings(3, 1, 16).map(MediaKind::valueOf).toSet(),
            value.getValue("languages").extensionStrings(16, 1, if (engine == "mihon") 32 else 16), value.getValue("capabilities").extensionStrings(5, 0, 16).toSet(),
            value.getValue("visibility").extensionString(if (engine == "mihon") 32 else 16), if (engine == "mihon") value.getValue("versionName").extensionString(128) else null)
    }
    fun discovery(value: NativeProfileDiscovery) = buildJsonObject {
        put("profile", value.profileId); put("code", code(value.code)); put("configurationRevision", value.configurationRevision)
        put("sources", JsonArray(value.sources.map(::source)))
    }
    fun discovery(value: JsonObject): NativeProfileDiscovery {
        value.fields("profile", "code", "configurationRevision", "sources")
        return NativeProfileDiscovery(value.getValue("profile").extensionString(128), code(value.getValue("code").extensionObject()),
            value.getValue("configurationRevision").extensionInteger(0, MAX_EXTENSION_INTEGER), value.getValue("sources").extensionArray(128, 1).map { source(it.extensionObject()) })
    }
    private fun version(value: JsonElement): Int? {
        if (value == JsonNull) return null
        val version = (value as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: error("Invalid native version")
        require(version in -1..Int.MAX_VALUE.toLong()); return version.toInt()
    }
}

private fun nativeLabel(value: String, max: Int) { require(value.codePointCount(0, value.length) in 1..max
    && value.none { it < ' ' || it == '\u007f' } && Charsets.UTF_8.newEncoder().canEncode(value)) }
private fun nativeClass(value: String) { require(value.length in 1..512 && Regex("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*").matches(value)) }
