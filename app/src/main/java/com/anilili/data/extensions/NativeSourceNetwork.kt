package com.anilili.data.extensions

import com.anilili.data.remote.AppDns
import com.anilili.data.remote.LegacyTrustAnchors.withLegacyTrustAnchors
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.*
import okio.ForwardingSource
import okio.buffer

/** Private per-call SDK client. Native code remains trusted app code, not a network sandbox. */
internal class NativeSourceNetwork(private val context: NativePrivateAccess,
    now: () -> Long = System::currentTimeMillis, session: String = context.cookieSession,
    private val maxBodyBytes: Long = 8L * 1024 * 1024) : Closeable {
    init { require(maxBodyBytes in 1..16L * 1024 * 1024) }
    private val closed = AtomicBoolean(false)
    private val responses = mutableMapOf<ResponseBody, Call>()
    private val calls = mutableSetOf<Call>()
    private val cookies = NativeSourceCookies(context, now, session, ::current)
    private val requestHeaders = NativeSourceRequestHeaders(cookies)
    val client: OkHttpClient = OkHttpClient.Builder().withLegacyTrustAnchors()
        .dns(SourceNetworkGuard(AppDns)).authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
        .dispatcher(Dispatcher().apply { maxRequests = 8; maxRequestsPerHost = 4 })
        .cookieJar(cookies).connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            current(); publicUrl(chain.request().url)
            val call = chain.call()
            synchronized(responses) {
                if (closed.get() || calls.size >= 32) throw IOException("Native request lifetime limit")
                check(calls.add(call))
            }
            var retained = false
            try {
                val response = chain.proceed(requestHeaders.bind(chain.request()))
                try {
                    current()
                    requireBodySize(response.body.contentLength())
                    val body = OwnedBody(response.body)
                    synchronized(responses) {
                        if (closed.get()) throw IOException("Native source network was retired")
                        responses[body] = call
                        retained = true
                    }
                    response.newBuilder().body(body).build()
                } catch (failure: Throwable) { response.close(); throw failure }
            } finally {
                if (!retained) synchronized(responses) { calls.remove(call) }
            }
        }
        .addNetworkInterceptor { chain ->
            current(); publicUrl(chain.request().url); chain.proceed(chain.request())
        }.addNetworkInterceptor(requestHeaders).build()
    init { context.onClose(this) }

    fun clearCookies() { current(); cookies.clear(); current() }

    private fun current() {
        if (closed.get()) throw IOException("Native source network was retired")
        try { context.requireCurrent() } catch (_: Exception) { throw IOException("Native source private context was retired") }
    }
    private fun publicUrl(url: HttpUrl) {
        try { requireSourceUrl(url) } catch (_: IllegalArgumentException) { throw IOException("Native source requires public HTTPS") }
    }
    private fun requireBodySize(size: Long) { if (size > maxBodyBytes) throw IOException("Native response byte limit") }

    private inner class OwnedBody(private val body: ResponseBody) : ResponseBody() {
        private val input by lazy {
            object : ForwardingSource(body.source()) {
                private var bytes = 0L
                override fun read(sink: okio.Buffer, byteCount: Long): Long {
                    current()
                    // Bound decoded bytes after OkHttp's transparent gzip handling.
                    val count = super.read(sink, minOf(byteCount, maxBodyBytes - bytes + 1))
                    if (count > 0) bytes += count
                    if (bytes > maxBodyBytes) { close(); throw IOException("Native response byte limit") }
                    return count
                }
                override fun close() {
                    try { super.close() } finally {
                        synchronized(responses) { responses.remove(this@OwnedBody)?.let(calls::remove) }
                    }
                }
            }.buffer()
        }
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun source() = input
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        client.dispatcher.cancelAll()
        val (activeCalls, activeBodies) = synchronized(responses) {
            (calls.toList() to responses.keys.toList()).also { calls.clear(); responses.clear() }
        }
        // Sources can derive a client with a different dispatcher. Track actual calls from
        // admission, including calls awaiting headers and delivered bodies no dispatcher lists.
        activeCalls.forEach { it.cancel() }
        activeBodies.forEach { try { it.close() } catch (_: Exception) { } }
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
        context.release(this)
    }
}
