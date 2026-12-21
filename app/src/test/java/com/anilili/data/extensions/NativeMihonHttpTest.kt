@file:Suppress("DEPRECATION")

package com.anilili.data.extensions

import android.app.Application
import android.webkit.CookieManager
import com.anilili.data.auth.SecureTokenStore
import eu.kanade.tachiyomi.PreferenceScreen
import eu.kanade.tachiyomi.network.AndroidCookieJar
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.model.*
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.defaultJson
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.buffer
import okio.ByteString.Companion.decodeHex
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.get
import cc.anilife.mihon.runtime.MihonSourceBindings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class NativeMihonHttpTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private var profile = "one"
    private val packageKey = "a".repeat(64)
    private val url = "https://source.example/".toHttpUrl()
    private lateinit var preferences: NativeSourcePreferences

    @Test fun legacyHostVersionMetadataKeepsThePublishedInstanceAbiAndOriginalSourceScope() = runBlocking<Unit> {
        val metadata = context.packageManager.getPackageInfo(context.packageName, 0).apply {
            versionName = "Anilife host fixture"; versionCode = 765432
        }
        org.robolectric.Shadows.shadowOf(context.packageManager).installPackage(metadata)
        assertTrue(runCatching { eu.kanade.tachiyomi.AppInfo.getVersionName() }.isFailure)
        preferences.open(profile, packageKey).use { owner -> NativeSourceNetwork(owner).use { network ->
            withNativeMihonBindings(owner, network) {
                val api = eu.kanade.tachiyomi.AppInfo::class.java
                val instance = api.getField("INSTANCE").get(null)
                val version = api.getMethod("getVersionName")
                assertFalse(java.lang.reflect.Modifier.isStatic(version.modifiers))
                assertEquals("Anilife host fixture", version.invoke(instance))
                assertEquals(765432, api.getMethod("getVersionCode").invoke(instance))
            }
        } }
        assertTrue(runCatching { eu.kanade.tachiyomi.AppInfo.getVersionName() }.isFailure)
    }

    @Test fun producerCompressionUsesTheOriginalTransportAndLimitsDecodedBodies() = runBlocking<Unit> {
        preferences.open(profile, packageKey).use { owner -> NativeSourceNetwork(owner, maxBodyBytes = 64).use { network ->
            withNativeMihonBindings(owner, network, "Anilife fixture") {
                val original = Injekt.get<NetworkHelper>().client
                // Merely linking Zstd is not native Android decoding evidence. The native codec is
                // packaged for APK/device qualification; gzip/Brotli decoding is exercised here.
                assertEquals("zstd", okhttp3.zstd.Zstd.encoding)
                fun client(bytes: ByteArray, encoding: String) = original.newBuilder()
                    .addInterceptor(CompressionInterceptor(Gzip, okhttp3.brotli.Brotli, okhttp3.zstd.Zstd))
                    .addInterceptor { chain ->
                        assertEquals(setOf("gzip", "br", "zstd"), chain.request().header("Accept-Encoding")?.split(',')?.map(String::trim)?.toSet())
                        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                            .header("Content-Encoding", encoding).body(bytes.toResponseBody()).build()
                    }.build()
                val expected = "Anilife private Comics response"
                val brotli = "1b1e00f8c529471a698b300aeaf02c44135bb2023ee2890bfbaf6bfc08".decodeHex().toByteArray()
                val gzip = okio.Buffer().also { buffer -> okio.GzipSink(buffer).buffer().use { it.writeUtf8(expected) } }.readByteArray()
                for ((bytes, encoding) in listOf(brotli to "br", gzip to "gzip")) {
                    val compressed = client(bytes, encoding)
                    assertSame(original.cookieJar, compressed.cookieJar); assertSame(original.dns, compressed.dns)
                    assertSame(original.dispatcher, compressed.dispatcher)
                    compressed.newCall(Request.Builder().url(url).build()).execute().use {
                        assertEquals(expected, it.body.string()); assertNull(it.header("Content-Encoding"))
                    }
                }
                val oversized = "1bff03f825f0a2b1402037".decodeHex().toByteArray() // 1024 decoded bytes.
                val failure = runCatching { client(oversized, "br").newCall(Request.Builder().url(url).build()).execute().use { it.body.string() } }.exceptionOrNull()
                assertTrue(failure is java.io.IOException)
                assertEquals("Native response byte limit", failure?.message)
            }
        } }
    }

    @Test fun currentProducerInterceptorsKeepPrivateTransportAndCloseOnlyExplicitChallenges() = runBlocking<Unit> {
        val closed = java.util.concurrent.atomic.AtomicInteger()
        preferences.open(profile, packageKey).use { owner -> NativeSourceNetwork(owner).use { network ->
            withNativeMihonBindings(owner, network, "Anilife fixture") {
                val client = Injekt.get<NetworkHelper>().client
                val names = client.interceptors.map { it.javaClass.simpleName }
                assertTrue(names.containsAll(listOf("UncaughtExceptionInterceptor", "UserAgentInterceptor", "CloudflareInterceptor")))
                assertEquals("UncaughtExceptionInterceptor", names.first())
                assertSame(network.client.cookieJar, client.cookieJar); assertSame(network.client.dns, client.dns)
                assertSame(network.client.dispatcher, client.dispatcher)
                fun terminal(mitigation: String?) = client.newBuilder().addInterceptor { chain ->
                    assertEquals("Anilife fixture", chain.request().header("User-Agent")); assertNull(chain.request().header("Authorization"))
                    val body = "private-challenge-fixture".toResponseBody()
                    val input = object : okio.ForwardingSource(body.source()) {
                        private var ended = false
                        override fun close() { if (!ended) { ended = true; closed.incrementAndGet() }; super.close() }
                    }.buffer()
                    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(403).message("fixture")
                        .header("Server", "cloudflare").apply { if (mitigation != null) header("cf-mitigated", mitigation) }
                        .body(object : ResponseBody() {
                            override fun contentType() = body.contentType()
                            override fun contentLength() = body.contentLength()
                            override fun source() = input
                        }).build()
                }.build()
                terminal(null).newCall(Request.Builder().url(url).build()).execute().use { assertEquals(403, it.code) }
                terminal("guardrails").newCall(Request.Builder().url(url).build()).execute().use { assertEquals(403, it.code) }
                val failure = runCatching { terminal("challenge").newCall(Request.Builder().url(url.newBuilder().addQueryParameter("token", "private-fixture").build()).build()).execute().close() }.exceptionOrNull()
                assertTrue(failure is eu.kanade.tachiyomi.network.interceptor.CloudflareChallengeException)
                assertEquals(3, closed.get())
                assertFalse(failure.toString().contains("private-fixture")); assertFalse(failure.toString().contains("private-challenge-fixture"))
            }
        } }
    }

    @Before fun open() {
        context.getSharedPreferences(SecureTokenStore.PREFS_NAME, 0).edit().clear().commit()
        preferences = NativeSourcePreferences(context) { profile }
    }

    private class FixtureSource : HttpSource(), ConfigurableSource {
        override val id = 7L
        override val name = "Fixture"
        override val lang = "en"
        override val supportsLatest = true
        override val baseUrl = "https://source.example"
        override fun setupPreferenceScreen(screen: PreferenceScreen) = Unit
        override fun popularMangaRequest(page: Int) = GET("$baseUrl/search?page=$page", headers)
        override fun popularMangaParse(response: Response) = MangasPage(listOf(SManga.create().apply {
            url = "/title"; title = response.body.string()
        }), true)
        override fun mangaDetailsParse(response: Response) = SManga.create().apply {
            url = "/title"; title = response.body.string(); description = "Details"
        }
        override fun chapterListParse(response: Response): List<SChapter> {
            response.close()
            return listOf(SChapter.create().apply { url = "/chapter"; name = "Extra"; chapter_number = 1.5f })
        }
        override fun pageListParse(response: Response): List<Page> {
            response.close()
            return listOf(Page(8, imageUrl = "https://source.example/image"), Page(0, "https://source.example/resolve"))
        }
        override fun imageUrlParse(response: Response) = response.body.string()
    }

    @Test fun sourceCallsUseOriginalEncryptedPreferencesHeadersCookiesAndPageOrder() = runBlocking<Unit> {
        val requested = mutableListOf<Request>()
        preferences.open(profile, packageKey).use { owner -> NativeSourceNetwork(owner).use { network ->
            network.client.cookieJar.saveFromResponse(url, listOf(Cookie.Builder().name("session").value("private-fixture")
                .hostOnlyDomain(url.host).path("/").secure().build()))
            val routed = network.client.newBuilder().addInterceptor { chain ->
                requested += chain.request()
                val text = if (chain.request().url.encodedPath == "/resolve") "https://source.example/second-image" else "Fixture title"
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                    .body(text.toResponseBody()).build()
            }.build()
            withNativeMihonBindings(owner, network, "Anilife fixture", client = routed) {
                val source = FixtureSource()
                assertSame(network.client.cookieJar, source.client.cookieJar)
                assertTrue(source.getSourcePreferences().edit().putString("login", "private-preference-fixture").commit())
                assertEquals("private-preference-fixture", owner.getSharedPreferences("source_7", 0).getString("login", null))
                val title = source.getPopularManga(1).mangas.single()
                val details = source.getMangaUpdate(title, emptyList(), true, true)
                assertEquals("Details", details.manga.description); assertTrue(details.manga.initialized)
                assertEquals(1.5f, details.chapters.single().chapter_number)
                val pages = source.getPageList(details.chapters.single())
                assertEquals(listOf(8, 0), pages.map { it.index })
                assertNull(pages[1].imageUrl)
                assertEquals("https://source.example/second-image", source.getImageUrl(pages[1]))
                assertEquals(5, requested.size)
                requested.forEach {
                    assertEquals("Anilife fixture", it.header("User-Agent")); assertNull(it.header("Authorization"))
                    // This synthetic application interceptor runs before OkHttp's cookie bridge.
                    // Verify the source client's actual retained private jar for each target;
                    // NativeSourceRequestHeadersTest covers the final wire/redirect headers.
                    assertNull(it.header("Cookie"))
                    assertEquals(listOf("session=private-fixture"), source.client.cookieJar.loadForRequest(it.url).map { cookie -> "${cookie.name}=${cookie.value}" })
                }
            }
        } }
        assertFalse(context.getSharedPreferences("source_7", 0).contains("login"))
        assertFalse(context.getSharedPreferences(SecureTokenStore.PREFS_NAME, 0).all.toString().contains("private-preference-fixture"))
        profile = "two"
        preferences.open(profile, packageKey).use { owner -> NativeSourceNetwork(owner).use { network ->
            withNativeMihonBindings(owner, network) {
                assertNull(FixtureSource().getSourcePreferences().getString("login", null))
                assertTrue(Injekt.get<NetworkHelper>().cookieJar.get(url).isEmpty())
            }
        } }
    }

    @Test fun sdkCookieRemovalIsScopedAndRetiredClientsCannotBorrowTheNextCall() = runBlocking<Unit> {
        val platform = CookieManager.getInstance()
        platform.setCookie(url.toString(), "foreign=untouched; Path=/; Secure")
        lateinit var retiredClient: OkHttpClient
        lateinit var retiredJar: AndroidCookieJar
        preferences.open(profile, packageKey).use { owner -> NativeSourceNetwork(owner).use { network ->
            var requests = 0
            val routed = network.client.newBuilder().addInterceptor { chain ->
                requests++
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                    .body("fixture".toResponseBody()).build()
            }.build()
            network.client.cookieJar.saveFromResponse(url, listOf(Cookie.Builder().name("private").value("one").hostOnlyDomain(url.host).path("/").build()))
            withNativeMihonBindings(owner, network, client = routed) {
                val helper = Injekt.get<NetworkHelper>()
                retiredClient = helper.client
                retiredJar = AndroidCookieJar()
                assertNull(retiredJar.manager)
                assertEquals(1, retiredJar.remove(url, listOf("private")))
                assertTrue(retiredJar.get(url).isEmpty())
                retiredJar.saveFromResponse(url, listOf(Cookie.Builder().name("again").value("one").hostOnlyDomain(url.host).path("/").build()))
                retiredJar.removeAll()
                assertTrue(retiredJar.get(url).isEmpty())
            }
            assertTrue(runCatching { retiredJar.get(url) }.isFailure)
            assertTrue(runCatching { retiredClient.newCall(GET(url)).execute().close() }.isFailure)
            assertEquals(0, requests)
            withNativeMihonBindings(owner, network) {
                assertTrue(runCatching { retiredJar.get(url) }.isFailure)
                assertTrue(Injekt.get<NetworkHelper>().cookieJar.get(url).isEmpty())
            }
        } }
        assertTrue(platform.getCookie(url.toString()).contains("foreign=untouched"))
    }

    @Test fun anUnrelatedClientCannotReplaceThePrivateCookieOrRequestOwner() = runBlocking<Unit> {
        preferences.open(profile, packageKey).use { owner -> NativeSourceNetwork(owner).use { network ->
            var entered = false
            assertTrue(runCatching { withNativeMihonBindings(owner, network, client = OkHttpClient()) { entered = true } }.isFailure)
            assertFalse(entered)
        } }
    }

    @Test fun defaultJsonIsResolvedPerCallInsteadOfCachingTheFirstOwnersBinding() = runBlocking<Unit> {
        val one = Json { ignoreUnknownKeys = true }
        val two = Json { ignoreUnknownKeys = false }
        MihonSourceBindings.withBindings({}, { addSingleton(one) }) { assertSame(one, defaultJson) }
        assertTrue(runCatching { defaultJson }.isFailure)
        MihonSourceBindings.withBindings({}, { addSingleton(two) }) { assertSame(two, defaultJson) }
    }
}
