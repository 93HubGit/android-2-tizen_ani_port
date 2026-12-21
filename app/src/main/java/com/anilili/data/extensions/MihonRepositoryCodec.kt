package com.anilili.data.extensions

import kotlinx.serialization.json.*

/** Exact public offer snapshots for the existing registry cache; not package or publisher consent. */
internal object MihonRepositoryCodec {
    fun offer(value: MihonExtensionOffer) = buildJsonObject {
        put("engine", "mihon"); put("repository", value.repositoryUrl); put("package", value.packageName); put("name", value.name)
        put("versionCode", value.versionCode); put("versionName", value.versionName); put("library", value.declaredLibrary)
        put("downloadUrl", value.downloadUrl); put("iconUrl", value.iconUrl?.let(::JsonPrimitive) ?: JsonNull)
        put("visibility", value.visibility); put("metadataSha256", value.metadataSha256)
        put("sources", JsonArray(value.sources.map { source -> buildJsonObject {
            put("id", source.id); put("name", source.name); put("language", source.language)
            put("homeUrlSha256", source.homeUrlSha256?.let(::JsonPrimitive) ?: JsonNull)
        } }))
    }

    fun offer(value: JsonObject): MihonExtensionOffer {
        value.fields("engine", "repository", "package", "name", "versionCode", "versionName", "library", "downloadUrl", "iconUrl", "visibility", "metadataSha256", "sources")
        require(value.getValue("engine").extensionString(32) == "mihon")
        val sources = value.getValue("sources").extensionArray(256, 1).map { raw ->
            val source = raw.extensionObject().also { it.fields("id", "name", "language", "homeUrlSha256") }
            MihonSourceOffer(source.getValue("id").extensionString(20), source.getValue("name").extensionString(256),
                source.getValue("language").extensionString(32), source.getValue("homeUrlSha256").let {
                    if (it == JsonNull) null else it.extensionString(64, EXTENSION_HASH)
                })
        }
        return MihonExtensionOffer(value.getValue("repository").extensionString(512), value.getValue("package").extensionString(255),
            value.getValue("name").extensionString(256), value.getValue("versionCode").extensionInteger(1, Int.MAX_VALUE.toLong()).toInt(),
            value.getValue("versionName").extensionString(128), value.getValue("library").extensionString(32), value.getValue("downloadUrl").extensionString(8192),
            value.getValue("iconUrl").let { if (it == JsonNull) null else it.extensionString(8192) }, value.getValue("visibility").extensionString(32),
            value.getValue("metadataSha256").extensionString(64, EXTENSION_HASH), sources)
    }
}
