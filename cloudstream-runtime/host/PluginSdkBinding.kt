package com.lagradost.cloudstream3

import android.content.Context
import com.lagradost.nicehttp.Requests
import kotlinx.coroutines.ThreadContextElement
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Routing only: approved native code is not an Android security sandbox. */
internal class PluginSdkBinding(val context: Context, val requests: Requests) :
    ThreadContextElement<PluginSdkBinding?>, AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PluginSdkBinding> {
        private val thread = ThreadLocal<PluginSdkBinding?>()
        fun current(): PluginSdkBinding? = thread.get()?.also { check(it.active) { "Native SDK call has ended" } }
    }
    @Volatile private var active = true
    fun retire() { active = false }
    override fun updateThreadContext(context: CoroutineContext): PluginSdkBinding? =
        thread.get().also { thread.set(this) }
    override fun restoreThreadContext(context: CoroutineContext, oldState: PluginSdkBinding?) { thread.set(oldState) }
}

internal actual fun currentPluginRequests(): Requests? = PluginSdkBinding.current()?.requests
internal actual fun requireUnboundPluginRequests() {
    check(PluginSdkBinding.current() == null) { "Native source cannot replace its SDK network binding" }
}

internal fun currentPluginContext(): Context? = PluginSdkBinding.current()?.context
internal fun requireMatchingPluginContext(context: Context?): Boolean {
    val bound = currentPluginContext() ?: return false
    check(context === bound) { "Native source cannot replace its SDK context binding" }
    return true
}
