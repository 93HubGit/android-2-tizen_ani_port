// SPDX-License-Identifier: Apache-2.0
package eu.kanade.tachiyomi.network.interceptor

import cc.anilife.mihon.runtime.MihonSourceBindings
import java.io.IOException
import okhttp3.Interceptor
import okhttp3.Response

/** Host compatibility with real ownership and challenge detection; never an automatic solver.
 * The existing source-private cookie jar remains authoritative. A challenge must be completed
 * through a supported user browser flow; its HTML is never returned as catalogue/image bytes.
 */
class CloudflareInterceptor(private val requireCurrent: () -> Unit = MihonSourceBindings.ownedGuard()) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        requireCurrent()
        val response = chain.proceed(chain.request())
        try {
            requireCurrent()
            if (response.header("cf-mitigated").equals("challenge", ignoreCase = true)) throw CloudflareChallengeException()
            return response
        } catch (failure: Throwable) { response.close(); throw failure }
    }
}

/** Constant, privacy-safe reason. No request URL, challenge HTML, cookies or reusable session. */
class CloudflareChallengeException : IOException("This source requires browser verification before retrying")
