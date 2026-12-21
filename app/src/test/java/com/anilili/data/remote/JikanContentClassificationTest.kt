package com.anilili.data.remote

import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class JikanContentClassificationTest {
    private lateinit var server: MockWebServer
    private lateinit var transport: OkHttpClient
    private lateinit var source: JikanClient
    @Before fun open() {
        server = MockWebServer().apply { start() }
        transport = OkHttpClient.Builder().addInterceptor { chain ->
            val original = chain.request()
            check(original.url.host == "api.jikan.moe" && original.url.encodedPath == "/v4/anime/123")
            chain.proceed(original.newBuilder().url(server.url(original.url.encodedPath)).build()).newBuilder().request(original).build()
        }.build()
        source = JikanClient(transport, Json)
    }
    @After fun close() {
        transport.dispatcher.cancelAll(); transport.connectionPool.evictAll(); transport.dispatcher.executorService.shutdown()
        server.shutdown()
    }
    @Test fun verifiedMalRecordKeepsItsOwnAdvisoryWithoutClaimingAnOfficialUsMovieOrTvCertificate() = runBlocking<Unit> {
        server.enqueue(MockResponse().setBody("""{"data":{"mal_id":123,"rating":"PG-13 - Teens 13 or older"}}"""))
        val rating = source.contentClassification(123)!!
        assertEquals("PG-13", rating.label); assertEquals("MyAnimeList", rating.source)
        assertEquals("catalogue-advisory", rating.scheme); assertNull(rating.region)
        assertEquals("PG-13 - Teens 13 or older", rating.description)
        assertEquals("/v4/anime/123", server.takeRequest(2, TimeUnit.SECONDS)!!.path)
    }
    @Test fun absentAndUnknownRatingsStayUnknownAndDoNotBecomeChildSafeFromAnAdultFlagOrScore() = runBlocking<Unit> {
        for (rating in listOf("null", "\"Unknown\"", "\"Unexpected new advisory\"")) {
            server.enqueue(MockResponse().setBody("""{"data":{"mal_id":123,"rating":$rating,"score":10,"isAdult":false}}"""))
            assertNull(source.contentClassification(123))
        }
        server.enqueue(MockResponse().setResponseCode(404)); assertNull(source.contentClassification(123))
    }
    @Test fun wrongTitleMalformedMetadataOutageAndRedirectsAreFailuresRatherThanAReusableNoRatingAnswer() = runBlocking<Unit> {
        val responses = listOf(MockResponse().setResponseCode(429), MockResponse().setResponseCode(503),
            MockResponse().setResponseCode(302).setHeader("Location", "https://another.example/title"),
            MockResponse().setBody("""{"data":{"mal_id":124,"rating":"G - All Ages"}}"""),
            MockResponse().setBody("""{"data":{"mal_id":"123","rating":"G - All Ages"}}"""),
            MockResponse().setBody("""{"data":{"mal_id":123,"rating":5}}"""),
            MockResponse().setBody("not json"), MockResponse().setBody(" ".repeat(512 * 1024 + 1)))
        for (response in responses) {
            server.enqueue(response)
            assertTrue(runCatching { source.contentClassification(123) }.isFailure)
        }
        assertEquals(responses.size, server.requestCount)
    }
    @Test(timeout = 15_000) fun leavingTheDetailCancelsThePendingMetadataCall() = runBlocking<Unit> {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val work = launch { source.contentClassification(123) }
        withContext(Dispatchers.IO) { assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)) }
        withTimeout(5000) { work.cancelAndJoin() }
        assertTrue(work.isCancelled)
    }
}
