package cc.anilife.mihon.runtime

import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ThreadContextElement
import kotlinx.coroutines.withContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektRegistrar
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.registry.default.DefaultRegistrar

/**
 * Resolve the SDK's global Injekt ABI through the original coroutine owner, never a process-wide
 * current profile. This routes trusted native code; it does not sandbox application permissions.
 */
object MihonSourceBindings {
    private class Binding(val registrar: InjektRegistrar, val requireCurrent: () -> Unit) :
        ThreadContextElement<Binding?>, AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Binding>
        val active = AtomicBoolean(true)
        fun current(): Binding = also {
            check(active.get()) { "Comics source call has ended" }
            requireCurrent()
        }
        override fun updateThreadContext(context: CoroutineContext) = thread.get().also { thread.set(this) }
        override fun restoreThreadContext(context: CoroutineContext, oldState: Binding?) { thread.set(oldState) }
    }

    private val thread = ThreadLocal<Binding?>()
    private var installed: InjektScope? = null

    /** Capture for owned network/preferences objects that may later run on an SDK worker thread. */
    fun ownedGuard(): () -> Unit {
        val owner = requireNotNull(thread.get()) { "Comics SDK setup requires its original source call" }.current()
        return { owner.current(); Unit }
    }

    /** Explicit UI callbacks may re-enter only their captured, still-live visit. */
    class CallbackScope internal constructor(private val guard: () -> Unit, private val enter: () -> Closeable) {
        fun <T> call(action: () -> T): T = enter().use { guard(); action().also { guard() } }
        override fun toString() = "OwnedComicsCallbackScope"
    }

    fun callbackScope(): CallbackScope {
        val owner = requireNotNull(thread.get()) { "Comics callbacks need their original source scope" }.current()
        return CallbackScope({ owner.current(); Unit }, {
            owner.current()
            val previous = thread.get()
            check(previous == null || previous === owner) { "Comics callback belongs to another source scope" }
            thread.set(owner)
            Closeable { thread.set(previous) }
        })
    }

    /** Lazy host setup only. No source, credentials, application context or private values live here. */
    @Synchronized private fun routing(): InjektScope {
        installed?.let {
            check(Injekt === it) { "Comics dependency routing was replaced" }
            return it
        }
        val registrar = Proxy.newProxyInstance(InjektRegistrar::class.java.classLoader,
            arrayOf(InjektRegistrar::class.java)) { proxy, method, arguments ->
            if (method.declaringClass == Any::class.java) {
                when (method.name) {
                    "toString" -> "OwnedComicsDependencyRouter"
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === arguments?.singleOrNull()
                    else -> error("Unsupported router method")
                }
            } else {
                val owner = requireNotNull(thread.get()) { "Comics SDK access requires its original source call" }.current()
                try { method.invoke(owner.registrar, *(arguments ?: emptyArray())) }
                catch (failure: InvocationTargetException) { throw failure.targetException }
            }
        } as InjektRegistrar
        return InjektScope(registrar).also { installed = it; Injekt = it }
    }

    /** Call before extension constructors/static initialization; retire after children have drained. */
    suspend fun <T> withBindings(requireCurrent: () -> Unit, configure: InjektRegistrar.() -> Unit,
        action: suspend () -> T): T {
        check(thread.get() == null) { "Nested Comics source owners are not supported" }
        routing()
        requireCurrent()
        val registrar = DefaultRegistrar()
        val binding = Binding(registrar, requireCurrent)
        try { return withContext(binding) {
            binding.current()
            registrar.configure()
            action().also { binding.current() }
        } }
        finally { binding.active.set(false) }
    }
}
