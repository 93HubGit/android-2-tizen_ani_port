package com.anilili.data.extensions

import cc.anilife.mihon.runtime.MihonSourceBindings
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.get

class MihonSourceBindingsTest {
    private class ProfileValue(val profile: String)

    @Test fun explicitUiCallbacksKeepTheirOwnerAndRestoreTheCallingThreadEvenAfterFailure() = runBlocking<Unit> {
        lateinit var callback: MihonSourceBindings.CallbackScope
        MihonSourceBindings.withBindings({}, { addSingleton(ProfileValue("original")) }) {
            callback = MihonSourceBindings.callbackScope()
            val failure = AtomicReference<Throwable?>()
            val raw = Thread {
                try {
                    assertTrue(runCatching { Injekt.get<ProfileValue>() }.isFailure)
                    assertEquals("original", callback.call { Injekt.get<ProfileValue>().profile })
                    assertTrue(runCatching { callback.call { error("fixture") } }.isFailure)
                    assertTrue(runCatching { Injekt.get<ProfileValue>() }.isFailure)
                } catch (error: Throwable) { failure.set(error) }
            }
            raw.start(); raw.join(5000); assertFalse(raw.isAlive); failure.get()?.let { throw it }
        }
        assertTrue(runCatching { callback.call { Injekt.get<ProfileValue>() } }.isFailure)
        assertTrue(runCatching { Injekt.get<ProfileValue>() }.isFailure)
    }

    @Test fun uiCallbacksCannotReplaceAnotherActiveOwnersBindings() = runBlocking<Unit> {
        val entered = CompletableDeferred<MihonSourceBindings.CallbackScope>(); val release = CompletableDeferred<Unit>()
        val first = launch(Dispatchers.Default) {
            MihonSourceBindings.withBindings({}, { addSingleton(ProfileValue("first")) }) {
                entered.complete(MihonSourceBindings.callbackScope()); release.await()
            }
        }
        try {
            val callback = entered.await()
            MihonSourceBindings.withBindings({}, { addSingleton(ProfileValue("second")) }) {
                assertTrue(runCatching { callback.call { Injekt.get<ProfileValue>() } }.isFailure)
                assertEquals("second", Injekt.get<ProfileValue>().profile)
            }
        } finally { release.complete(Unit); first.join() }
    }

    @Test fun dependenciesConstructedDuringSetupCaptureAnOwnerThatCannotBeBorrowedLater() = runBlocking<Unit> {
        var oldGuard: (() -> Unit)? = null
        MihonSourceBindings.withBindings({}, {
            oldGuard = MihonSourceBindings.ownedGuard()
            addSingleton(ProfileValue("first"))
        }) { requireNotNull(oldGuard).invoke() }
        assertTrue(runCatching { requireNotNull(oldGuard).invoke() }.isFailure)
        MihonSourceBindings.withBindings({}, { addSingleton(ProfileValue("second")) }) {
            assertTrue(runCatching { requireNotNull(oldGuard).invoke() }.isFailure)
            assertEquals("second", Injekt.get<ProfileValue>().profile)
            MihonSourceBindings.ownedGuard().invoke()
        }
    }

    @Test fun concurrentCallsAndDispatcherChangesKeepTheOriginalPrivateDependencies() = runBlocking<Unit> {
        coroutineScope {
            val ready = CompletableDeferred<Unit>()
            val first = async(Dispatchers.Default) {
                MihonSourceBindings.withBindings({}, { addSingleton(ProfileValue("first")) }) {
                    val original = Injekt.get<ProfileValue>()
                    ready.complete(Unit)
                    repeat(30) { withContext(Dispatchers.IO) { yield(); assertSame(original, Injekt.get<ProfileValue>()) } }
                    original.profile
                }
            }
            val second = async(Dispatchers.Default) {
                ready.await()
                MihonSourceBindings.withBindings({}, { addSingleton(ProfileValue("second")) }) {
                    repeat(30) { yield(); assertEquals("second", Injekt.get<ProfileValue>().profile) }
                    Injekt.get<ProfileValue>().profile
                }
            }
            assertEquals("first", first.await()); assertEquals("second", second.await())
        }
        assertTrue(runCatching { Injekt.get<ProfileValue>() }.isFailure)
    }

    @Test fun detachedThreadsCannotBorrowAnotherActiveProfilesScope() = runBlocking<Unit> {
        MihonSourceBindings.withBindings({}, { addSingleton(ProfileValue("owner")) }) {
            val result = AtomicReference<Throwable?>()
            val raw = Thread { result.set(runCatching { Injekt.get<ProfileValue>() }.exceptionOrNull()) }
            raw.start(); raw.join(5000)
            assertFalse(raw.isAlive); assertNotNull(result.get())
            assertEquals("owner", Injekt.get<ProfileValue>().profile)
        }
    }

    @Test fun revocationFailureAndCancellationDoNotPublishOrLeaveABoundOwner() = runBlocking<Unit> {
        val active = AtomicBoolean(true)
        val failure = runCatching {
            MihonSourceBindings.withBindings({ check(active.get()) }, { addSingleton(ProfileValue("revoked")) }) {
                active.set(false)
                Injekt.get<ProfileValue>()
            }
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertTrue(runCatching { Injekt.get<ProfileValue>() }.isFailure)
        val entered = CompletableDeferred<Unit>()
        val job = launch {
            MihonSourceBindings.withBindings({}, { addSingleton(ProfileValue("cancelled")) }) {
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        entered.await(); job.cancelAndJoin()
        assertTrue(runCatching { Injekt.get<ProfileValue>() }.isFailure)
        MihonSourceBindings.withBindings({}, { addSingleton(ProfileValue("next")) }) { assertEquals("next", Injekt.get<ProfileValue>().profile) }
    }
}
