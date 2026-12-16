package com.anilili.data.extensions

import com.anilili.data.remote.AppDns
import com.anilili.data.remote.LegacyTrustAnchors.withLegacyTrustAnchors
import java.io.Closeable
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.ForwardingSource
import okio.buffer

/** Private per-call SDK client. Native code remains trusted app code, not a network sandbox. */
internal class NativeSourceNetwork(private val context: NativeSourcePreferences.NativePreferenceContext,
    private val now: () -> Long = System::currentTimeMillis, private val session: String = PROCESS_SESSION) : Closeable {
    private val closed = AtomicBoolean(false)
    private val responses = mutableMapOf<ResponseBody, Call>()
    private val prefs = context.runtimePreferences("anilife_native_cookies_v1")
    val client: OkHttpClient = OkHttpClient.Builder().withLegacyTrustAnchors()
        .dns(SourceNetworkGuard(AppDns)).authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
        .dispatcher(Dispatcher().apply { maxRequests = 8; maxRequestsPerHost = 4 })
        .cookieJar(PrivateCookies()).connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            current(); publicUrl(chain.request().url)
            val response = chain.proceed(chain.request())
            try {
                current()
                requireBodySize(response.body.contentLength())
                val body = OwnedBody(response.body)
                synchronized(responses) {
                    if (closed.get() || responses.size >= 32) throw IOException("Native response lifetime limit")
                    responses[body] = chain.call()
                }
                response.newBuilder().body(body).build()
            } catch (failure: Throwable) { response.close(); throw failure }
        }
        .addNetworkInterceptor { chain ->
            current(); publicUrl(chain.request().url); chain.proceed(chain.request())
        }.build()
    init { context.onClose(this) }

    private fun current() {
        if (closed.get()) throw IOException("Native source network was retired")
        try { context.requireCurrent() } catch (_: Exception) { throw IOException("Native source private context was retired") }
    }
    private fun publicUrl(url: HttpUrl) {
        try { requireSourceUrl(url) } catch (_: IllegalArgumentException) { throw IOException("Native source requires public HTTPS") }
    }
    private fun requireBodySize(size: Long) { if (size > MAX_BODY_BYTES) throw IOException("Native response byte limit") }

    private inner class OwnedBody(private val body: ResponseBody) : ResponseBody() {
        private val input by lazy {
            object : ForwardingSource(body.source()) {
                private var bytes = 0L
                override fun read(sink: okio.Buffer, byteCount: Long): Long {
                    current()
                    // Bound decoded bytes after OkHttp's transparent gzip handling.
                    val count = super.read(sink, minOf(byteCount, MAX_BODY_BYTES - bytes + 1))
                    if (count > 0) bytes += count
                    if (bytes > MAX_BODY_BYTES) { close(); throw IOException("Native response byte limit") }
                    return count
                }
                override fun close() { try { super.close() } finally { synchronized(responses) { responses.remove(this@OwnedBody) } } }
            }.buffer()
        }
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun source() = input
    }

    private class StoredCookie(val origin: String, val cookie: Cookie, val session: String) {
        override fun toString() = "StoredNativeCookie"
    }
    private inner class PrivateCookies : CookieJar {
        override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(COOKIE_LOCK) {
            current(); publicUrl(url); read().map { it.cookie }.filter { it.matches(url) }
        }
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = synchronized(COOKIE_LOCK) {
            current(); publicUrl(url)
            require(cookies.size <= 128 && cookies.all { it.toString().length <= 4096 }) { "Native cookie limit" }
            fun key(cookie: Cookie) = listOf(cookie.name, cookie.domain, cookie.path, cookie.hostOnly.toString())
            val replacements = cookies.map(::key).toSet()
            val origin = url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString()
            val rows = (read().filter { key(it.cookie) !in replacements } + cookies.filter { it.expiresAt > now() }
                .map { StoredCookie(origin, it, if (it.persistent) "" else session) }).takeLast(128)
            val value = buildJsonObject { put("items", JsonArray(rows.map { stored -> buildJsonObject {
                put("origin", stored.origin); put("cookie", stored.cookie.toString()); put("session", stored.session)
            } })) }.toString()
            require(value.toByteArray(Charsets.UTF_8).size <= 32768) { "Native cookie byte limit" }
            if (!prefs.edit().putString("cookies", value).commit()) throw IOException("Native source cookies could not be saved")
        }
        private fun read(): List<StoredCookie> {
            val text = prefs.getString("cookies", null) ?: return emptyList()
            val root = extensionJson(text.toByteArray(Charsets.UTF_8), 32768).also { it.fields("items") }
            return root.getValue("items").extensionArray(128).mapNotNull { raw ->
                val row = raw.extensionObject().also { it.fields("origin", "cookie", "session") }
                val origin = row.getValue("origin").extensionString(512)
                val url = requireNotNull(origin.toHttpUrlOrNull()) { "Invalid native cookie origin" }.also(::publicUrl)
                val cookie = requireNotNull(Cookie.parse(url, row.getValue("cookie").extensionString(4096))) { "Invalid native cookie" }
                val storedSession = requireNotNull(row.sourceText("session", 64))
                if (cookie.expiresAt <= now() || !cookie.persistent && storedSession != session) null else StoredCookie(origin, cookie, storedSession)
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        client.dispatcher.cancelAll()
        val active = synchronized(responses) { responses.toList().also { responses.clear() } }
        // Dispatcher no longer lists an asynchronous call after it delivered response headers.
        // Retain/cancel the actual calls too, before closing a concurrently blocked body reader.
        active.map { it.second }.distinct().forEach { it.cancel() }
        active.forEach { try { it.first.close() } catch (_: Exception) { } }
        client.connectionPool.evictAll()
        context.release(this)
    }
    private companion object {
        const val MAX_BODY_BYTES = 8L * 1024 * 1024
        val COOKIE_LOCK = Any()
        val PROCESS_SESSION = UUID.randomUUID().toString()
    }
}
