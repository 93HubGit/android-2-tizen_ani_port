package com.anilili.data.extensions

import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

/** A fresh original-profile lease for HTTP images/streaming, never a closed SDK invocation. */
internal class NativePlaybackContext internal constructor(private val context: NativeSourcePreferences.NativePreferenceContext,
    private val verify: suspend () -> Unit = {}) : Closeable {
    private val stamp = context.stamp()
    private val closed = AtomicBoolean(false)
    private val lock = Any()
    private var transport: Closeable? = null
    val cookies = NativeSourceCookies(context, requireCurrent = ::requireCurrent)
    init { context.onClose(this) }
    fun requireCurrent() {
        check(!closed.get()) { "Native playback context ended" }
        context.requireStamp(stamp)
    }
    suspend fun verifyAuthority() { requireCurrent(); verify(); requireCurrent() }
    fun attach(resource: Closeable) {
        try { synchronized(lock) { requireCurrent(); check(transport == null); transport = resource } }
        catch (failure: Throwable) { try { resource.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }; throw failure }
    }
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val resource = synchronized(lock) { transport.also { transport = null } }
        try { resource?.close() } finally { context.release(this); context.close() }
    }
    override fun toString() = "NativePlaybackContext"
}
