package com.anilili.data.extensions

import eu.kanade.tachiyomi.source.model.Page
import org.junit.Assert.*
import org.junit.Test

class NativeMihonImageIdentityTest {
    private fun mdPages(host: String, time: Long) = listOf("first.jpg", "second.jpg").mapIndexed { index, file ->
        Page(index, "$host,https://api.mangadex.org/at-home/server/chapter,$time", "/data/hash/$file")
    }
    @Test fun actualAtHomeTransportShapeHasDistinctStablePagesAcrossHostAndTokenRefresh() {
        val old = mdPages("https://old-cdn.example", 1800000000000)
        val fresh = mdPages("https://new-cdn.example", 1800000600000)
        val ids = mihonPageIdentities("source", "chapter", old)
        assertEquals(2, ids.toSet().size)
        assertEquals(ids, mihonPageIdentities("source", "chapter", fresh))
        assertEquals(ids.reversed(), mihonPageIdentities("source", "chapter", fresh.reversed()))
        assertEquals(ids.take(1), mihonPageIdentities("source", "chapter", old.take(1)))
        assertEquals(ids.take(1), mihonPageIdentities("source", "chapter", fresh.take(1)))
        assertNotEquals(ids, mihonPageIdentities("another-source", "chapter", old))
        assertNotEquals(ids, mihonPageIdentities("source", "another-chapter", old))
        assertEquals("https://old-cdn.example,https://api.mangadex.org/at-home/server/chapter,1800000000000", old.first().url)
        assertEquals("/data/hash/first.jpg", old.first().imageUrl)
    }
    @Test fun ordinaryUniquePageLocatorsKeepTheirExistingIdentityDespiteImageResolutionChanges() {
        val old = listOf(Page(99, "https://source.example/page/a", null), Page(3, "https://source.example/page/b", "https://image.example/b?old"))
        val fresh = listOf(Page(0, old[0].url, "https://image.example/a?new"), Page(1, old[1].url, "https://image.example/b?new"))
        assertEquals(mihonPageIdentities("source", "chapter", old), mihonPageIdentities("source", "chapter", fresh))
    }
    @Test fun unaddressedOrDuplicateLocatorsCannotCollapseSeveralPagesIntoOneSavedIdentity() {
        for (pages in listOf(listOf(Page(0), Page(1)),
            listOf(Page(0, "same", "same-image"), Page(1, "same", "same-image")))) {
            val ids = mihonPageIdentities("source", "chapter", pages)
            assertEquals(2, ids.toSet().size)
            assertEquals(ids, mihonPageIdentities("source", "chapter", pages))
        }
    }
}
