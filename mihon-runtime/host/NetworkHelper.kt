// SPDX-License-Identifier: Apache-2.0
// Adapted from the pinned Tachiyomi/Mihon host API; see UPSTREAM.json and the bundled licence.
package eu.kanade.tachiyomi.network

import android.content.Context
import cc.anilife.mihon.runtime.MihonSourceBindings
import eu.kanade.tachiyomi.network.interceptor.UncaughtExceptionInterceptor
import eu.kanade.tachiyomi.network.interceptor.UserAgentInterceptor
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import okhttp3.OkHttpClient
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Constructor receives the existing source/profile transport; there is no fallback app client. */
class NetworkHelper @JvmOverloads constructor(
    @Suppress("UNUSED_PARAMETER") context: Context,
    sharedClient: OkHttpClient,
    private val userAgent: String = "Anilife Sources",
    clearCookies: () -> Unit = { throw UnsupportedOperationException("Private cookie cleanup needs its source owner") },
) {
    private val requireCurrent = MihonSourceBindings.ownedGuard()
    val cookieJar = AndroidCookieJar(sharedClient.cookieJar, requireCurrent, clearCookies)
    private val ownedClient = sharedClient.newBuilder().apply {
        if (interceptors().none { it is UncaughtExceptionInterceptor }) interceptors().add(0, UncaughtExceptionInterceptor())
        interceptors().add(1, okhttp3.Interceptor { chain ->
            requireCurrent()
            val response = chain.proceed(chain.request())
            try { requireCurrent(); response } catch (failure: Throwable) { response.close(); throw failure }
        })
        addInterceptor(UserAgentInterceptor(::defaultUserAgentProvider))
        addInterceptor(CloudflareInterceptor(requireCurrent))
    }.build()

    init { require(userAgent.isNotBlank() && userAgent.length <= 1024 && userAgent.none { it < ' ' || it == '\u007f' }) }

    val client: OkHttpClient get() { requireCurrent(); return ownedClient }
    @Deprecated("The regular source client owns its private browser cookies", ReplaceWith("client"))
    val cloudflareClient: OkHttpClient get() = client
    // Keep original private dispatchers, body ownership and timeout limits for all derived clients.
    val downloadClient: OkHttpClient get() = client
    fun defaultUserAgentProvider(): String { requireCurrent(); return userAgent }

    companion object {
        fun defaultUserAgentProvider(): String = Injekt.get<NetworkHelper>().defaultUserAgentProvider()
    }
}
