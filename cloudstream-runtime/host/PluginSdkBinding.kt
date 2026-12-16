package com.lagradost.cloudstream3

import android.content.Context
import com.lagradost.nicehttp.Requests
import kotlinx.coroutines.ThreadContextElement
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import java.io.Closeable
import java.util.WeakHashMap
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.PluginRegistrationKind

/** Routing only: approved native code is not an Android security sandbox. */
internal class PluginSdkBinding(val context: Context, val requests: Requests) :
    ThreadContextElement<PluginSdkBinding?>, AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PluginSdkBinding> {
        private val thread = ThreadLocal<PluginSdkBinding?>()
        private val settings = PluginSettingsCallbackOwner()
        fun current(): PluginSdkBinding? = (thread.get() ?: settings.current())?.requireActive()
        internal fun bindSettings(binding: PluginSdkBinding) = settings.bind(binding)
    }
    @Volatile private var active = true
    internal fun requireActive() = also { check(active) { "Native SDK call has ended" } }
    @Volatile internal var registration: PluginRegistrationState? = null
    fun retire() { active = false; registration?.active = false; registration = null }
    override fun updateThreadContext(context: CoroutineContext): PluginSdkBinding? =
        thread.get().also { thread.set(this) }
    override fun restoreThreadContext(context: CoroutineContext, oldState: PluginSdkBinding?) { thread.set(oldState) }
}

/** One immutable owner for raw UI callbacks in a verified, single-use settings process.
 * Keep the retired binding until process death so a late callback cannot borrow unbound defaults.
 */
internal class PluginSettingsCallbackOwner {
    @Volatile private var owner: PluginSdkBinding? = null
    @Synchronized fun bind(binding: PluginSdkBinding) {
        check(owner == null) { "Native settings process was already used" }
        owner = binding
    }
    fun current(): PluginSdkBinding? = owner?.requireActive()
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

internal class PluginRegistrationState(val token: String) {
    @Volatile var active = true
    var providers = 0
    var extractors = 0
}

internal object PluginRegistrations {
    // Values must not retain their classloader key or private Context. Old live classes stay retired.
    private val owners = WeakHashMap<ClassLoader, PluginRegistrationState>()
    fun bind(loader: ClassLoader, token: String): Closeable {
        require(token.matches(Regex("[0-9a-f]{64}:[0-9a-f-]{36}")))
        val binding = requireNotNull(PluginSdkBinding.current()) { "Native registration needs an owned SDK call" }
        val state = synchronized(owners) {
            check(binding.registration == null && loader !in owners) { "Native classloader registration scope was already used" }
            PluginRegistrationState(token).also { owners[loader] = it; binding.registration = it }
        }
        return Closeable { synchronized(owners) {
            state.active = false
            if (binding.registration === state) binding.registration = null
        } }
    }
    fun withCurrent(plugin: BasePlugin, kind: PluginRegistrationKind, action: () -> Unit) = synchronized(owners) {
        val state = owners[plugin.javaClass.classLoader]
        if (state != null) {
            check(state.active && PluginSdkBinding.current()?.registration === state
                && (plugin.filename == null || plugin.filename == state.token)) { "Native provider registration is outside its owned load" }
            // Reserve attempts before SDK callbacks/getters can throw after a partial mutation.
            when (kind) {
                PluginRegistrationKind.PROVIDER -> { check(state.providers < 128) { "Native provider registration limit" }; state.providers++ }
                PluginRegistrationKind.EXTRACTOR -> { check(state.extractors < 256) { "Native extractor registration limit" }; state.extractors++ }
            }
        }
        action()
    }
}
