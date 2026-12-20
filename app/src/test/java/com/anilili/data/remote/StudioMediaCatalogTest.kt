package com.anilili.data.remote

import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class StudioMediaCatalogTest {
    private fun answer(query: String, studioId: Int, total: Int): String = buildJsonObject {
        put("data", buildJsonObject { put("Studio", buildJsonObject {
            put("id", studioId)
            Regex("p([0-9]+): media").findAll(query).forEach { match ->
                val page = match.groupValues[1].toInt()
                put("p$page", buildJsonObject {
                    put("pageInfo", buildJsonObject { put("currentPage", page); put("hasNextPage", page * 25 < total) })
                    put("nodes", JsonArray(((page - 1) * 25 + 1..minOf(page * 25, total)).map { id -> buildJsonObject { put("id", id) } }))
                })
            }
        }) })
    }.toString()

    @Test fun aStudioWithMoreThan500TitlesIsCompleteAndThenReused() = runBlocking<Unit> {
        val queries = mutableListOf<String>()
        val catalog = StudioMediaCatalog(post = { query, variables ->
            queries += query
            assertEquals(JsonPrimitive(42), variables["studioId"])
            assertTrue(query.contains("sort: [ID]")); assertTrue(query.contains("hasNextPage"))
            answer(query, 42, 526)
        })
        assertEquals((1..526).toList(), catalog.ids(42))
        assertEquals(2, queries.size)
        assertTrue(queries[1].contains("p21:"))
        assertEquals((1..526).toList(), catalog.ids(42))
        assertEquals(2, queries.size)
    }

    @Test fun validEmptyMembershipIsCachedButPartialOrWrongIdentityIsNot() = runBlocking<Unit> {
        var calls = 0
        var broken = true
        val catalog = StudioMediaCatalog(post = { query, _ ->
            calls++
            if (broken) """{"data":{"Studio":{"id":41}}}""" else answer(query, 42, 0)
        })
        assertTrue(runCatching { catalog.ids(42) }.isFailure)
        broken = false
        assertTrue(catalog.ids(42).isEmpty()); assertTrue(catalog.ids(42).isEmpty())
        assertEquals(2, calls)
    }

    @Test fun graphqlErrorsMissingPagesAndInvalidContinuationAreNotSuccessfulEmptyFilters() = runBlocking<Unit> {
        for (body in listOf(
            """{"errors":[{"message":"fixture failure"}],"data":{"Studio":{"id":42}}}""",
            """{"data":{"Studio":null}}""",
            """{"data":{"Studio":{"id":42}}}""",
            """{"data":{"Studio":{"id":42,"p1":{"nodes":[],"pageInfo":{"currentPage":1,"hasNextPage":true}}}}}""",
            """{"data":{"Studio":{"id":42,"p1":{"nodes":[{"id":1}],"pageInfo":{"currentPage":2,"hasNextPage":false}}}}}""",
            """{"data":{"Studio":{"id":42,"p1":{"nodes":[{"id":"1"}],"pageInfo":{"currentPage":1,"hasNextPage":false}}}}}""",
        )) {
            var invalid = true
            var calls = 0
            val catalog = StudioMediaCatalog(post = { query, _ -> calls++; if (invalid) body else answer(query, 42, 1) })
            assertTrue(body, runCatching { catalog.ids(42) }.isFailure)
            invalid = false
            assertEquals(listOf(1), catalog.ids(42)); assertEquals(2, calls)
        }
    }

    @Test fun paginationLimitsFailWithoutCachingATruncatedMembership() = runBlocking<Unit> {
        var total = 26
        var calls = 0
        val catalog = StudioMediaCatalog(post = { query, _ -> calls++; answer(query, 42, total) }, maxPages = 1)
        assertTrue(runCatching { catalog.ids(42) }.exceptionOrNull() is IOException)
        total = 25
        assertEquals((1..25).toList(), catalog.ids(42)); assertEquals(2, calls)
    }

    @Test fun cacheExpiresIsBoundedAndCanBeExplicitlyRefreshed() = runBlocking<Unit> {
        var clock = 0L
        val requests = mutableListOf<Int>()
        val catalog = StudioMediaCatalog(post = { query, variables ->
            val id = variables.getValue("studioId").jsonPrimitive.int
            requests += id
            answer(query, id, 1)
        }, now = { clock }, maxEntries = 2, ttlMs = 1000)
        catalog.ids(1); catalog.ids(2); catalog.ids(1); catalog.ids(3); catalog.ids(2)
        assertEquals(listOf(1, 2, 3, 2), requests)
        catalog.ids(2, refresh = true)
        assertEquals(5, requests.size)
        clock = 1000
        catalog.ids(2)
        assertEquals(6, requests.size)
    }

    @Test fun visibilityScopesAndRevocationCannotShareOrPublishFilteredMembership() = runBlocking<Unit> {
        var calls = 0
        var total = 1
        var active = true
        var revokeDuringFetch = false
        val catalog = StudioMediaCatalog(post = { query, _ ->
            calls++
            if (revokeDuringFetch) active = false
            answer(query, 42, total)
        })
        assertEquals(listOf(1), catalog.ids(42, scope = "restricted"))
        total = 3
        assertEquals(listOf(1, 2, 3), catalog.ids(42, scope = "allowed"))
        assertEquals(listOf(1), catalog.ids(42, scope = "restricted")); assertEquals(2, calls)
        revokeDuringFetch = true
        assertTrue(runCatching { catalog.ids(42, scope = "revoked", requireCurrent = { check(active) }) }.isFailure)
        active = true; revokeDuringFetch = false
        assertEquals(listOf(1, 2, 3), catalog.ids(42, scope = "revoked", requireCurrent = { check(active) }))
        assertEquals(4, calls)
    }

    @Test fun cancellationReleasesTheWalkAndConcurrentSameScopeRequestsShareTheCompleteAnswer() = runBlocking<Unit> {
        var calls = 0
        var block = true
        val entered = CompletableDeferred<Unit>()
        val catalog = StudioMediaCatalog(post = { query, _ ->
            calls++
            if (block) { entered.complete(Unit); awaitCancellation() }
            answer(query, 42, 1)
        })
        val cancelled = launch { catalog.ids(42) }
        entered.await(); cancelled.cancelAndJoin(); block = false
        assertEquals(listOf(1), catalog.ids(42)); assertEquals(2, calls)
        val gate = CompletableDeferred<Unit>()
        val waiting = CompletableDeferred<Unit>()
        var sharedCalls = 0
        val shared = StudioMediaCatalog(post = { query, _ -> sharedCalls++; waiting.complete(Unit); gate.await(); answer(query, 42, 2) })
        val first = async { shared.ids(42) }
        waiting.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) { shared.ids(42) }
        gate.complete(Unit)
        assertEquals(listOf(1, 2), first.await()); assertEquals(first.await(), second.await()); assertEquals(1, sharedCalls)
    }
}
