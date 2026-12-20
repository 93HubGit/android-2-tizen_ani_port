package com.anilili.data.extensions

import android.app.Application
import com.anilili.data.library.SourceLibraryStore
import com.anilili.data.model.MediaKind
import com.anilili.data.privacy.IncognitoMode
import com.anilili.data.reading.ReadingProgressStore
import com.anilili.data.storage.MediaDatabase
import java.io.File
import java.util.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class OfficialComicsExtensionTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private var database: MediaDatabase? = null
    private var controller: SourceSessionController? = null
    private fun bytes(name: String) = javaClass.classLoader!!.getResourceAsStream("official-comics/$name")!!.use { it.readBytes() }
    @After fun close() = runBlocking<Unit> {
        controller?.close(); database?.close(); context.deleteDatabase("official-comics.db"); IncognitoMode.set(false)
    }

    @Test(timeout = 60_000) fun publishedSignedComicsPackageInstallsAndReadsThroughTheExistingRuntimeWithExactSavedProgress() = runBlocking<Unit> {
        val trust = ExtensionRepositoryTrust.Official
        // Fixed capture time inside the original producer validity interval, not an expiry bypass.
        val captureTime = 1_797_780_000L
        val manifest = bytes("manifest.json")
        val feed = ExtensionFeedVerifier.accept(manifest, trust, captureTime)
        val source = feed.packages.single { it.sourceId == "mangapill" }
        assertEquals("1.0.1", source.version); assertEquals(setOf(MediaKind.MANGA), source.contentKinds)
        assertEquals(ExtensionCompatibility.APP_VERSION, source.compatibility(6, 22, "armeabi-v7a"))
        assertNull(source.compatibility(7, 22, "armeabi-v7a"))
        val artifacts = mapOf(source.code.url to bytes("mangapill.js"), source.licence.url to bytes("LICENSE.txt"),
            source.provenance.url to Base64.getDecoder().decode(bytes("provenance-base64.txt").toString(Charsets.US_ASCII).trim()))
        for (artifact in listOf(source.code, source.licence, source.provenance))
            ExtensionFeedVerifier.verifyArtifact(artifacts.getValue(artifact.url), artifact)
        assertEquals("GPL-3.0-only", source.licenceId)
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = if (request.url.toString() == trust.baseUrl + "manifest.json") manifest else artifacts.getValue(request.url.toString())
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture").body(body.toResponseBody()).build()
        }.build()
        check(context.getDatabasePath("official-comics.db").parentFile!!.let { it.isDirectory || it.mkdirs() })
        val db = MediaDatabase(context, "official-comics.db").also { database = it }
        IncognitoMode.init(context); IncognitoMode.set(false)
        val registry = ExtensionRepositoryRegistry(db, ExtensionFeedClient(transport)) { captureTime }
        registry.add(trust); registry.refresh(trust.baseUrl)
        val installed = registry.commitPackage(registry.stagePackage(trust.baseUrl, source.identity, source.entrySha256,
            7, 22, "armeabi-v7a"), 7, 22, "armeabi-v7a")
        val titleUrl = "https://mangapill.com/manga/123/fixture"
        val chapterUrl = "https://mangapill.com/chapters/123-001/fixture-chapter"
        val searchHtml = """<a href="/manga/123/fixture"><figure><img data-src="https://images.example/cover.jpg"></figure></a><a href="/manga/123/fixture"><div class="line-clamp-2">Fixture comic</div></a>"""
        val detailHtml = """<h1>Fixture comic</h1><img class="rounded" data-src="https://images.example/cover.jpg"><p class="text-sm">Synthetic description.</p><a href="/chapters/123-001/fixture-chapter"><div>Chapter 1.5 - Fixture</div></a>"""
        val pageHtml = """<img class="js-page" data-src="https://images.example/page-1.png"><img class="js-page" data-src="https://images.example/page-2.png">"""
        val requests = mutableListOf<String>()
        val runtime = SourceSessionController(registry, true, 7, 22, "armeabi-v7a", { "comics-profile" }, { true },
            { JsonObject(emptyMap()) }, MutableStateFlow(0L), MutableStateFlow(false),
            { File("src/main/assets/extensions/predecessor-bootstrap.js").readText() },
            { packageInfo -> QuickJsSourceHost { method, arguments ->
                assertEquals("fetch", method)
                val request = arguments.jsonObject
                assertEquals(packageInfo.sourceId, request.getValue("__src").jsonPrimitive.content)
                assertEquals("https://mangapill.com/", request.getValue("headers").jsonObject.entries
                    .single { it.key.equals("Referer", true) }.value.jsonPrimitive.content)
                val url = request.getValue("url").jsonPrimitive.content
                requests += url
                val html = when {
                    url.startsWith("https://mangapill.com/search?") -> searchHtml
                    url == titleUrl -> detailHtml
                    url == chapterUrl -> pageHtml
                    else -> error("Unexpected fixture document")
                }
                buildJsonObject { put("status", 200); put("body", html) }
            } }).also { controller = it }
        val catalogue = SourceCatalogRepository(runtime)
        val title = catalogue.search(installed.ownerKey, "official-comics", "Fixture comic", 1).items.single()
        assertEquals(MediaKind.MANGA, title.ref.kind); assertEquals("Fixture comic", title.title)
        assertNull(title.isAdult) // A comic with no classifier must not become child-safe by default.
        val detail = catalogue.detail(installed.ownerKey, "official-comics", title)
        val units = catalogue.units(installed.ownerKey, "official-comics", detail.item)
        assertEquals("1.5", units.single().ordinal)
        assertEquals(detail.units!!.single().ref, units.single().ref)
        val pages = catalogue.pages(installed.ownerKey, "official-comics", units.single())
        assertEquals(2, pages.size); assertEquals(installed.ownerKey, pages.first().authority!!.installation.ownerKey)
        val png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGP4////fwAJ+wP9KobjigAAAABJRU5ErkJggg==")
        val imageTransport = OkHttpClient.Builder().addInterceptor { chain ->
            assertEquals("https://mangapill.com/", chain.request().header("Referer"))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture").body(png.toResponseBody()).build()
        }.build()
        SourceImageRepository(context, true, runtime::requireCurrent) { SourceHttpBroker(imageTransport) }.load(pages.first()).use {
            assertArrayEquals(png, it.file.readBytes())
        }
        val library = SourceLibraryStore(context, db)
        val account = db.accountScope("comics-profile")
        library.save(account, installed, detail.item, "CURRENT")
        val history = library.prepareHistory(account, installed, detail.item, units.single(), false)
        val progress = ReadingProgressStore(db)
        progress.save(account.profileId, detail.item.ref, units.single().unitId, 1, 2, false, account = account, history = history)
        val reopened = library.open(account, title.ref)!!
        assertEquals(title.ref, reopened.item.ref); assertEquals(units.single().unitId, reopened.unitId)
        assertEquals(1, progress.get(account.profileId, title.ref, units.single().unitId)!!.position)
        assertEquals(listOf(true, false, false, false), requests.map { it.contains("/search?") })
    }
}
