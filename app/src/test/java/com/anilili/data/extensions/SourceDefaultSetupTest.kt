package com.anilili.data.extensions

import android.app.Application
import com.anilili.data.storage.MediaDatabase
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import okio.Buffer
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
class SourceDefaultSetupTest {
    private val publisher = FixtureExtensionPublisher()
    private lateinit var database: MediaDatabase
    private lateinit var server: MockWebServer
    private lateinit var registry: ExtensionRepositoryRegistry
    private lateinit var installer: SourcePackageInstaller
    @Volatile private var envelope = ByteArray(0)
    private val allowed = AtomicBoolean(true)
    private val offline = AtomicBoolean(false)
    private val failOnePackage = AtomicBoolean(false)
    private val retireDuringDownload = AtomicBoolean(false)
    private val manifestRequests = AtomicInteger()
    private val name = "source-default-setup.db"
    @Before fun open() {
        val context = RuntimeEnvironment.getApplication(); context.deleteDatabase(name)
        database = MediaDatabase(context, name)
        envelope = publish(1)
        server = MockWebServer().apply {
            dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.path!!.endsWith("manifest.json")) {
                        manifestRequests.incrementAndGet()
                        return if (offline.get()) MockResponse().setResponseCode(503) else MockResponse().setBody(Buffer().write(envelope))
                    }
                    if (request.path!!.contains("/packages/")) {
                        if (retireDuringDownload.getAndSet(false)) allowed.set(false)
                        if (failOnePackage.getAndSet(false)) return MockResponse().setResponseCode(503)
                    }
                    return publisher.artifacts[request.path]?.let { MockResponse().setBody(Buffer().write(it)) } ?: MockResponse().setResponseCode(404)
                }
            }
            start()
        }
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            check(request.url.host == java.net.URI(publisher.base).host)
            chain.proceed(request.newBuilder().url(server.url(request.url.encodedPath)).build()).newBuilder().request(request).build()
        }.build()
        registry = ExtensionRepositoryRegistry(database, ExtensionFeedClient(transport)) { publisher.now + 100 }
        installer = SourcePackageInstaller(registry, true, 7, 22, "armeabi-v7a")
    }
    private fun publish(version: Int) = publisher.publish(version, codeOverride = "throw new Error('do not execute during setup');",
        additionalSourceIds = listOf("second-source"))
    private fun setup(api: Int = 22) = SourceDefaultSetup(registry, installer, 7, api, "armeabi-v7a",
        { check(allowed.get()) { "Profile or setup choice changed" } }, publisher.trust)
    @After fun close() { server.shutdown(); database.close(); RuntimeEnvironment.getApplication().deleteDatabase(name) }

    @Test fun freshSetupInstallsEveryCompatibleOfferWithoutExecutingCodeOrUpdatingExistingPackages() = runBlocking<Unit> {
        assertEquals(SourceDefaultSetupResult(2, 0, 0, 0), setup().run())
        val first = registry.installedSources()
        assertEquals(2, first.size); assertTrue(first.all { it.active && it.versionCode == 1L })
        assertEquals(SourceDefaultSetupResult(0, 2, 0, 0), setup().run())
        envelope = publish(2)
        assertEquals(SourceDefaultSetupResult(0, 2, 0, 0), setup().run())
        assertEquals(first, registry.installedSources())
    }

    @Test fun explicitPackageAndRepositoryRemovalsSurviveRepeatedSetup() = runBlocking<Unit> {
        setup().run()
        val removed = registry.installedSources().first()
        registry.uninstallSource(removed.ownerKey, removed.lifecycle)
        assertEquals(SourceDefaultSetupResult(0, 2, 0, 0), setup().run())
        assertFalse(registry.installationFor(removed.baseUrl, removed.identity)!!.active)
        registry.remove(publisher.base)
        val requests = manifestRequests.get()
        assertEquals(SourceDefaultSetupResult(0, 0, 0, 0), setup().run())
        assertEquals(requests, manifestRequests.get()); assertTrue(registry.repositories().isEmpty())
        assertEquals(1, registry.installedSources().size)
    }

    @Test fun incompatibleOffersStayUnavailableInsteadOfBeingCalledInstalled() = runBlocking<Unit> {
        assertEquals(SourceDefaultSetupResult(0, 0, 2, 0), setup(api = 21).run())
        assertTrue(registry.installedSources().isEmpty())
    }

    @Test fun oneFailedPackageDoesNotBlockTheOtherAndRetryKeepsTheVerifiedInstallation() = runBlocking<Unit> {
        failOnePackage.set(true)
        assertEquals(SourceDefaultSetupResult(1, 0, 0, 1), setup().run())
        val retained = registry.installedSources().single()
        assertEquals(SourceDefaultSetupResult(1, 1, 0, 0), setup().run())
        assertEquals(retained, registry.installationFor(retained.baseUrl, retained.identity))
    }

    @Test fun offlineSetupRemainsRetryableAndNeverPublishesAnInstallation() = runBlocking<Unit> {
        offline.set(true)
        assertTrue(runCatching { setup().run() }.isFailure)
        assertTrue(registry.installedSources().isEmpty())
        offline.set(false)
        assertEquals(2, setup().run().installed)
    }

    @Test fun optOutBeforeWorkOrProfileChangeDuringStagingPreventsPublication() = runBlocking<Unit> {
        allowed.set(false)
        assertTrue(runCatching { setup().run() }.isFailure)
        assertEquals(0, manifestRequests.get()); assertTrue(registry.repositories().isEmpty())
        allowed.set(true); retireDuringDownload.set(true)
        assertTrue(runCatching { setup().run() }.isFailure)
        assertTrue(registry.installedSources().isEmpty())
        allowed.set(true)
        assertEquals(2, setup().run().installed)
    }
}
