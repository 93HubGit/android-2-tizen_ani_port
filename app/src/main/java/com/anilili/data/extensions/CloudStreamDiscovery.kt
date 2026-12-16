package com.anilili.data.extensions

import com.anilili.data.model.MediaKind
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.TvType

/** Called only inside the approved host scope. No executable objects escape discovery. */
internal fun describeCloudStreamSources(code: NativePackageCode, providers: List<MainAPI>, settings: Boolean,
    discriminators: Map<String, String>): List<NativeSourceDescription> {
    require(providers.size in 1..128 && discriminators.size <= 128)
    val classCounts = providers.groupingBy { it.javaClass.name }.eachCount()
    val usedChoices = mutableSetOf<String>()
    val sources = providers.map { provider ->
        val selector = NativeCloudStreamSelector(provider.javaClass.name, provider.name,
            extensionSha256(provider.mainUrl.toByteArray(Charsets.UTF_8)))
        val discriminator = if (classCounts.getValue(selector.className) == 1) null else {
            usedChoices += selector.fingerprint
            requireNotNull(discriminators[selector.fingerprint]) { "Repeated native provider classes need explicit stable identity choices" }
        }
        val kinds = provider.supportedTypes.map(::cloudStreamKind).toSet()
        NativeSourceDescription(code.packageKey, discriminator, selector, code.nativeVersion, kinds,
            listOf(provider.lang.ifBlank { "und" }), setOf("search", "detail", "episodes", "streams") + if (settings) setOf("settings") else emptySet(),
            if (provider.supportedTypes.any { it.name == "NSFW" }) "adult" else "general")
    }
    require(discriminators.keys == usedChoices) { "Native identity choices no longer match discovery" }
    NativeProfileDiscovery("validation", code, 0, sources)
    return sources
}

internal fun cloudStreamKind(type: TvType): MediaKind = when (type) {
    TvType.Anime, TvType.AnimeMovie, TvType.OVA -> MediaKind.ANIME
    TvType.Movie, TvType.Torrent -> MediaKind.MOVIE
    else -> MediaKind.TV
}
