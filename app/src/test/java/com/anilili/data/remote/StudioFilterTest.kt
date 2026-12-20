package com.anilili.data.remote

import com.anilili.data.model.DiscoverFilters
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioFilterTest {

    @Test fun studioSuggestionsDistinguishRealNoMatchFromMissingOrPartialResponses() {
        assertEquals(emptyList<Any>(), studioSuggestionsFromResponse(Json, """{"data":{"Page":{"studios":[]}}}"""))
        val valid = """{"data":{"Page":{"studios":[{"id":42,"name":"Fixture","isAnimationStudio":true},{"id":9,"name":"Production company","isAnimationStudio":false}]}}}"""
        assertEquals(listOf(42), studioSuggestionsFromResponse(Json, valid).map { it.id })
        for (body in listOf("{}", """{"data":{"Page":{}}}""", """{"data":{"Page":{"studios":[{"id":42}]}}}""",
            """{"errors":[{"message":"unavailable"}],"data":{"Page":{"studios":[]}}}""")) {
            assertTrue(runCatching { studioSuggestionsFromResponse(Json, body) }.isFailure)
        }
    }

    @Test fun studioComposesWithDubbedExcludedAndTheOtherCatalogueFilters() {
        val filters = DiscoverFilters(studioId = 42, studioName = "Fixture", query = " title ",
            genres = setOf("Action"), excludedGenres = setOf("Horror"), tags = setOf("Adventure"), excludedTags = setOf("Gore"),
            year = 2024, season = "FALL", format = "MOVIE", status = "FINISHED", country = "JP", source = "MANGA",
            episodesMin = 1, episodesMax = 12, minimumScore = 80, dubbedOnly = true, sort = "POPULARITY_DESC")
        val ids = discoverMediaIds(filters, listOf(1, 2, 3), setOf(2, 3, 8))
        assertEquals(listOf(2, 3), ids)
        val variables = discoverVariables(filters, page = 2, perPage = 30, hideAdult = true, mediaIds = ids, excludedIds = setOf(3))
        assertEquals(listOf(JsonPrimitive(2), JsonPrimitive(3)), variables["mediaIds"]?.jsonArray)
        assertEquals(listOf(JsonPrimitive(3)), variables["excludedIds"]?.jsonArray)
        for ((key, value) in mapOf("search" to "title", "season" to "FALL", "format" to "MOVIE", "status" to "FINISHED",
            "country" to "JP", "source" to "MANGA")) assertEquals(JsonPrimitive(value), variables[key])
        assertEquals(listOf(JsonPrimitive("Action")), variables["genres"]?.jsonArray)
        assertEquals(listOf(JsonPrimitive("Horror")), variables["excludedGenres"]?.jsonArray)
        assertEquals(listOf(JsonPrimitive("Adventure")), variables["tags"]?.jsonArray)
        assertEquals(listOf(JsonPrimitive("Gore")), variables["excludedTags"]?.jsonArray)
        assertEquals(JsonPrimitive(2024), variables["year"])
        assertEquals(JsonPrimitive(0), variables["episodesMin"]); assertEquals(JsonPrimitive(13), variables["episodesMax"])
        assertEquals(JsonPrimitive(79), variables["minimumScore"]); assertEquals(JsonPrimitive(false), variables["isAdult"])
        assertEquals(listOf(JsonPrimitive("POPULARITY_DESC")), variables["sort"]?.jsonArray)
        assertEquals(emptyList<Int>(), discoverMediaIds(filters, listOf(1), setOf(9)))
    }

    @Test
    fun `studio is counted as one active catalog filter`() {
        val filters = DiscoverFilters(
            studioId = 569,
            studioName = "MAPPA",
            year = 2025,
        )

        assertEquals(2, filters.activeCount)
    }

    @Test
    fun `discover variables send studio id to AniList`() {
        val variables = discoverVariables(
            filters = DiscoverFilters(
                query = "  action  ",
                studioId = 569,
                studioName = "MAPPA",
            ),
            page = 2,
            perPage = 30,
            hideAdult = false,
            mediaIds = listOf(113415, 110277),
        )

        assertEquals(JsonPrimitive("action"), variables["search"])
        assertEquals(
            listOf(JsonPrimitive(113415), JsonPrimitive(110277)),
            variables["mediaIds"]?.jsonArray,
        )
        assertEquals(JsonPrimitive(2), variables["page"])
        assertNull(variables["studioName"])
        assertFalse("isAdult" in variables)
    }
}
