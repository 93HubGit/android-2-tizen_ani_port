@file:OptIn(com.lagradost.cloudstream3.Prerelease::class, com.lagradost.cloudstream3.UnsafeSSL::class)

package cc.anilife.runtime

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.insecureApp
import com.lagradost.cloudstream3.utils.DataStore
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class PluginContextLifetimeTest {
    /** A scoped fixture only; production still needs its existing encrypted configuration owner. */
    private fun context(label: String): Context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            baseContext.getSharedPreferences("fixture_${label}_$name", mode)
    }

    @Test fun concurrentPackagesCannotRebindAnotherActiveSdkCall() = runBlocking<Unit> {
        val previous = RuntimeEnvironment.getApplication()
        CloudStreamApp.setContext(previous)
        val one = context("one"); val two = context("two")
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val first = async {
            CloudStreamApp.withPluginContext(one) {
                CloudStreamApp.setKey("shared-key", "first")
                entered.complete(Unit); release.await()
                assertSame(one, CloudStreamApp.getContext())
                assertEquals("first", CloudStreamApp.getKey<String>("shared-key"))
            }
        }
        entered.await()
        val secondEntered = CompletableDeferred<Unit>()
        val second = async {
            CloudStreamApp.withPluginContext(two) {
                secondEntered.complete(Unit)
                assertNull(CloudStreamApp.getKey<String>("shared-key"))
                CloudStreamApp.setKey("shared-key", "second")
            }
        }
        yield(); assertFalse(secondEntered.isCompleted)
        release.complete(Unit); first.await(); second.await()
        assertEquals("first", DataStore.getKeyForFixture(one, "shared-key"))
        assertEquals("second", DataStore.getKeyForFixture(two, "shared-key"))
        assertSame(previous, CloudStreamApp.getContext())
    }

    @Test fun cancellationReleasesTheSdkContextAndAllowsTheNextPackage() = runBlocking<Unit> {
        val previous = RuntimeEnvironment.getApplication()
        CloudStreamApp.setContext(previous)
        val one = context("cancelled"); val two = context("after-cancel")
        val entered = CompletableDeferred<Unit>()
        val first = launch {
            CloudStreamApp.withPluginContext(one) { entered.complete(Unit); awaitCancellation() }
        }
        entered.await()
        val second = async {
            CloudStreamApp.withPluginContext(two) { assertSame(two, CloudStreamApp.getContext()) }
        }
        first.cancelAndJoin(); withTimeout(5000) { second.await() }
        assertSame(previous, CloudStreamApp.getContext())
    }

    @Test fun failureAndUnexpectedGlobalRebindingRestoreThePreviousContext() = runBlocking<Unit> {
        val previous = RuntimeEnvironment.getApplication()
        CloudStreamApp.setContext(previous)
        val one = context("failure"); val other = context("foreign")
        assertTrue(runCatching { CloudStreamApp.withPluginContext(one) { error("fixture") } }.isFailure)
        assertSame(previous, CloudStreamApp.getContext())
        assertTrue(runCatching {
            CloudStreamApp.withPluginContext(one) { CloudStreamApp.setContext(other); "must not publish" }
        }.isFailure)
        assertSame(previous, CloudStreamApp.getContext())
    }

    @Test fun sourceNetworkDefaultsCannotLeakToTheNextPackageAndPreviousGlobalsAreRestored() = runBlocking<Unit> {
        val original = app; val originalInsecure = insecureApp
        val headers = original.defaultHeaders; val cookies = original.defaultCookies
        CloudStreamApp.withPluginContext(context("network-one")) {
            assertNotSame(original, app); assertSame(app, insecureApp)
            app.defaultHeaders = mapOf("Authorization" to "private-fixture")
            app.defaultCookies = mapOf("session" to "private-fixture")
        }
        CloudStreamApp.withPluginContext(context("network-two")) {
            assertFalse(app.defaultHeaders.containsKey("Authorization")); assertTrue(app.defaultCookies.isEmpty())
        }
        assertSame(original, app); assertSame(originalInsecure, insecureApp)
        assertEquals(headers, original.defaultHeaders); assertEquals(cookies, original.defaultCookies)
    }

    @Test fun cancellationAndNetworkRebindingRestoreBothClientsAndTlsBypassIsRejectedBeforeRequest() = runBlocking<Unit> {
        val original = app; val originalInsecure = insecureApp
        val entered = CompletableDeferred<Unit>()
        val caller = launch { CloudStreamApp.withPluginContext(context("network-cancel")) { entered.complete(Unit); awaitCancellation() } }
        entered.await(); caller.cancelAndJoin()
        assertSame(original, app); assertSame(originalInsecure, insecureApp)
        assertTrue(runCatching { CloudStreamApp.withPluginContext(context("network-rebind")) { app = original } }.isFailure)
        assertSame(original, app); assertSame(originalInsecure, insecureApp)
        CloudStreamApp.withPluginContext(context("network-tls")) {
            val failure = runCatching { app.get("https://fixture.example/", verify = false) }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
        }
    }

    private fun DataStore.getKeyForFixture(context: Context, key: String): String? =
        mapper.readValue(getSharedPrefs(context).getString(key, null), String::class.java)
}
