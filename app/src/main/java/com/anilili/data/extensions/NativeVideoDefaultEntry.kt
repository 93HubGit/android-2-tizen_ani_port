package com.anilili.data.extensions

import kotlinx.serialization.json.*

/** Exact release-reviewed video code and registrations, separate from mutable repository inventory. */
internal class NativeVideoDefaultEntry private constructor(override val code: NativePackageCode,
    val repository: CloudStreamRepositoryManifest, val offer: CloudStreamPluginOffer,
    private val minimumApi: Int, val sources: List<NativeSourceDescription>,
    override val offerProof: JsonObject) : NativeReleaseDefault {
    override fun compatible(sdk: Int) = sdk >= minimumApi

    fun requireSources(actual: List<NativeSourceDescription>) {
        fun proof(source: NativeSourceDescription) = extensionSha256(extensionCanonical(NativePackageCodec.source(source)))
        require(actual.map(::proof).sorted() == sources.map(::proof).sorted()) {
            "Video source registrations differ from the exact reviewed release package"
        }
    }

    companion object {
        fun parse(row: JsonObject): NativeVideoDefaultEntry {
            row.fields("code", "repositoryName", "listUrl", "name", "downloadUrl", "language", "tvTypes", "minSdk", "sources", "provenance")
            val code = NativePackageCodec.code(row.getValue("code").extensionObject())
            require(code.engine == "cloudstream" && code.explicitIdentity && code.nativeVersion != null && code.nativeVersion >= 0)
            val list = row.getValue("listUrl").extensionString(512).also { require(CloudStreamRepositoryFormat.repositoryUrl(it) == it) }
            val repository = CloudStreamRepositoryManifest(code.repositoryUrl,
                row.getValue("repositoryName").extensionString(128), null, listOf(list), null, extensionSha256(extensionCanonical(row)))
            val language = row.getValue("language").extensionString(16)
            val types = row.getValue("tvTypes").extensionStrings(64, 1, 64)
            val offer = CloudStreamPluginOffer(code.repositoryUrl, list, code.nativeId, true,
                row.getValue("name").extensionString(128), row.getValue("downloadUrl").extensionString(8192),
                code.nativeVersion, language, types, null, extensionSha256(extensionCanonical(row)))
            require(CloudStreamRepositoryFormat.repositoryUrl(offer.downloadUrl) == offer.downloadUrl)
            require(extensionCanonical(row.getValue("provenance")).size <= 8192)
            val minimumApi = row.getValue("minSdk").extensionInteger(22, 1000).toInt()
            val sources = row.getValue("sources").extensionArray(128, 1).map { NativePackageCodec.source(it.extensionObject()) }
            require(sources.all { it.packageKey == code.packageKey && it.engine == code.engine
                && it.nativeVersion == code.nativeVersion && it.discriminator == null })
            require(sources.map { it.sourceId }.distinct().size == sources.size)
            return NativeVideoDefaultEntry(code, repository, offer, minimumApi, sources, row)
        }
    }
}
