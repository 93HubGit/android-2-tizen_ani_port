package com.anilili.data.extensions

import android.app.Application
import com.anilili.data.auth.SecureTokenStore
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class NativeSourceImageHttpTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val packageKey = "a".repeat(64)
    private val first = "https://first.example/image".toHttpUrl()
    private val second = "https://second.example/image".toHttpUrl()
    private lateinit var preferences: NativeSourcePreferences
    private lateinit var server: MockWebServer
    private val brokers = mutableListOf<SourceHttpBroker>()
    @Before fun open() {
        context.getSharedPreferences(SecureTokenStore.PREFS_NAME, 0).edit().clear().commit()
        preferences = NativeSourcePreferences(context) { "viewer" }
        server = MockWebServer().apply { start() }
    }
    @After fun close() { brokers.forEach { it.close() }; preferences.pause(); server.shutdown() }
    private fun cookie(url: HttpUrl, value: String) = Cookie.Builder().name("session").value(value)
        .hostOnlyDomain(url.host).path("/").secure().httpOnly().build()
    private fun broker(): SourceHttpBroker {
        val owner = NativePlaybackContext(preferences.open("viewer", packageKey))
        val route = OkHttpClient.Builder().addInterceptor { chain ->
            val original = chain.request()
            val local = server.url(original.url.encodedPath).newBuilder().host("127.0.0.1").build()
            chain.proceed(original.newBuilder().url(local).build()).newBuilder().request(original).build()
        }.build()
        return SourceHttpBroker(route, owner).also(brokers::add)
    }

    @Test fun imageRedirectsUseMatchingPrivateCookiesAndPersistFullResponseScope() = runBlocking<Unit> {
        preferences.open("viewer", packageKey).use {
            NativeSourceCookies(it).apply { saveFromResponse(first, listOf(cookie(first, "one"))); saveFromResponse(second, listOf(cookie(second, "two"))) }
        }
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", second.toString()))
        server.enqueue(MockResponse().setBody("protected image").setHeader("Set-Cookie", "session=refreshed; Path=/; Secure; HttpOnly"))
        val output = ByteArrayOutputStream()
        broker().copyImage(SourcePageImage(first.toString(), Headers.Builder().add("Authorization", "private-first").build()), output)
        assertEquals("protected image", output.toString("UTF-8"))
        assertEquals("session=one", server.takeRequest(2, TimeUnit.SECONDS)!!.getHeader("Cookie"))
        val next = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("session=two", next.getHeader("Cookie")); assertNull(next.getHeader("Authorization"))
        preferences.open("viewer", packageKey).use {
            val saved = NativeSourceCookies(it).loadForRequest(second).single()
            assertEquals("refreshed", saved.value); assertTrue(saved.hostOnly && saved.httpOnly && saved.secure)
        }
        assertEquals(0L, preferences.configuration("viewer", packageKey))
    }

    @Test fun explicitImageCookieIsNotReplacedByPrivateJar() = runBlocking<Unit> {
        preferences.open("viewer", packageKey).use { NativeSourceCookies(it).saveFromResponse(first, listOf(cookie(first, "jar"))) }
        server.enqueue(MockResponse().setBody("image"))
        broker().copyImage(SourcePageImage(first.toString(), Headers.headersOf("Cookie", "manual=image")), ByteArrayOutputStream())
        assertEquals("manual=image", server.takeRequest(2, TimeUnit.SECONDS)!!.getHeader("Cookie"))
    }

    @Test(timeout = 15_000) fun profilePauseCancelsTheActualPendingImageCall() = runBlocking<Unit> {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val source = broker()
        val work = async(Dispatchers.IO) { runCatching { source.copyImage(SourcePageImage(first.toString(), Headers.Builder().build()), ByteArrayOutputStream()) } }
        checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        preferences.pause()
        assertTrue(withTimeout(5000) { work.await() }.isFailure)
        assertTrue(runCatching { source.copyImage(SourcePageImage(first.toString(), Headers.Builder().build()), ByteArrayOutputStream()) }.isFailure)
        assertEquals(1, server.requestCount)
    }

    @Test(timeout = 15_000) fun profilePauseCancelsAnImageAfterHeadersWhileItsBodyIsStillOpen() = runBlocking<Unit> {
        server.enqueue(MockResponse().setBody("image body").throttleBody(1, 1, TimeUnit.DAYS))
        val firstByte = CountDownLatch(1)
        val output = object : java.io.OutputStream() {
            override fun write(value: Int) { firstByte.countDown() }
            override fun write(bytes: ByteArray, offset: Int, count: Int) { if (count > 0) firstByte.countDown() }
        }
        val source = broker()
        val work = async(Dispatchers.IO) { runCatching { source.copyImage(SourcePageImage(first.toString(), Headers.Builder().build()), output) } }
        assertTrue(firstByte.await(5, TimeUnit.SECONDS))
        preferences.pause()
        assertTrue(withTimeout(5000) { work.await() }.isFailure)
        assertEquals(1, server.requestCount)
    }
}
