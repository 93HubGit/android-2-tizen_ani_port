package com.anilili.data.settings

import com.anilili.data.model.MediaKind
import com.anilili.data.model.MediaRef

internal enum class ContentMode(val storedValue: String, val kinds: Set<MediaKind>) {
    ANIME("anime", setOf(MediaKind.ANIME)),
    MOVIE_TV("movie_tv", setOf(MediaKind.MOVIE, MediaKind.TV)),
    MANGA("manga", setOf(MediaKind.MANGA, MediaKind.COMIC)),
    MANHWA("manhwa", setOf(MediaKind.MANGA, MediaKind.COMIC)),
    COMICS("comics_webtoon", setOf(MediaKind.MANGA, MediaKind.COMIC)),
    NOVEL("novel", setOf(MediaKind.NOVEL));

    fun matches(ref: MediaRef): Boolean = ref.kind in kinds && when (this) {
        MANHWA -> ref.format.equals("MANHWA", ignoreCase = true)
        COMICS -> ref.kind == MediaKind.COMIC || ref.format.equals("WEBTOON", ignoreCase = true)
        else -> true
    }

    companion object {
        fun fromStored(value: String?) = entries.firstOrNull { it.storedValue == value } ?: ANIME
    }
}

internal data class ContentSelection(val mode: ContentMode = ContentMode.ANIME, val streamingKind: MediaKind? = null) {
    init { require(streamingKind == null || streamingKind in setOf(MediaKind.MOVIE, MediaKind.TV)) }
    val kinds: Set<MediaKind> = if (mode == ContentMode.MOVIE_TV && streamingKind != null) setOf(streamingKind) else mode.kinds

    fun matches(ref: MediaRef) = ref.kind in kinds && mode.matches(ref)

    companion object {
        fun fromStored(mode: String?, streaming: String?) = ContentSelection(ContentMode.fromStored(mode),
            MediaKind.entries.firstOrNull { it.name == streaming && it in setOf(MediaKind.MOVIE, MediaKind.TV) })
    }
}
