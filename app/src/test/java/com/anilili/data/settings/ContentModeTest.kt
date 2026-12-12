package com.anilili.data.settings

import com.anilili.data.model.MediaKind
import com.anilili.data.model.MediaRef
import com.anilili.data.model.MediaSourceRef
import com.anilili.data.model.IdentityProvenance
import org.junit.Assert.*
import org.junit.Test

class ContentModeTest {
    private fun ref(kind: MediaKind, format: String? = null): MediaRef {
        val source = MediaSourceRef("quickjs", "fixture", "fixture", "same", IdentityProvenance("fixture"))
        return MediaRef(kind, source.mediaKey(kind), emptyList(), format, source)
    }

    @Test fun defaultsAndUnknownValuesFallBackWithoutInventingKinds() {
        assertEquals(ContentSelection(), ContentSelection.fromStored(null, null))
        assertEquals(ContentSelection(), ContentSelection.fromStored("future_mode", "MANGA"))
        ContentMode.entries.forEach { mode -> assertEquals(mode, ContentSelection.fromStored(mode.storedValue, null).mode) }
        assertEquals(setOf(MediaKind.MANGA, MediaKind.COMIC), ContentMode.MANHWA.kinds)
    }

    @Test fun filmAndSeriesFiltersPreserveTypedIdentityAndDontAffectOtherModes() {
        val film = ref(MediaKind.MOVIE); val series = ref(MediaKind.TV)
        assertTrue(ContentSelection(ContentMode.MOVIE_TV).matches(film))
        assertTrue(ContentSelection(ContentMode.MOVIE_TV).matches(series))
        assertFalse(ContentSelection(ContentMode.MOVIE_TV, MediaKind.MOVIE).matches(series))
        assertFalse(ContentSelection(ContentMode.MOVIE_TV, MediaKind.TV).matches(film))
        assertTrue(ContentSelection(ContentMode.MANGA, MediaKind.TV).matches(ref(MediaKind.MANGA)))
        assertFalse(ContentSelection(ContentMode.MOVIE_TV).matches(ref(MediaKind.ANIME)))
        try { ContentSelection(ContentMode.MOVIE_TV, MediaKind.MANGA); fail("Reading kind accepted as a streaming filter") }
        catch (_: IllegalArgumentException) { }
    }

    @Test fun narrowReadingModesRequireActualClassificationAndBroaderReadingRetainsUnknowns() {
        val unclassified = ref(MediaKind.MANGA)
        val manhwa = ref(MediaKind.MANGA, "manhwa")
        val webtoon = ref(MediaKind.MANGA, "WEBTOON")
        assertTrue(ContentMode.MANGA.matches(unclassified))
        assertFalse(ContentMode.MANHWA.matches(unclassified)); assertFalse(ContentMode.COMICS.matches(unclassified))
        assertTrue(ContentMode.MANHWA.matches(manhwa)); assertFalse(ContentMode.COMICS.matches(manhwa))
        assertTrue(ContentMode.COMICS.matches(webtoon)); assertFalse(ContentMode.MANHWA.matches(webtoon))
        assertTrue(ContentMode.COMICS.matches(ref(MediaKind.COMIC)))
        assertFalse(ContentMode.NOVEL.matches(webtoon))
        assertTrue(ContentMode.NOVEL.matches(ref(MediaKind.NOVEL)))
        assertEquals(MediaKind.MANGA, manhwa.kind)
    }
}
