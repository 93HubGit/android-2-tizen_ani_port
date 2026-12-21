package com.anilili.data.extensions

import android.app.Application
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.asObservable
import eu.kanade.tachiyomi.network.interceptor.rateLimit
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import okio.BufferedSource
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import rx.Subscriber

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class MihonHttpCancellationTest {
    @Test fun aCallTimeoutInterruptsSourceRateWaitingWithoutWaitingForTheWholePeriod() {
        val server = MockWebServer()
        server.start()
        server.enqueue(MockResponse().setBody("fixture"))
        val request = GET(server.url("/fixture"))
        val client = OkHttpClient.Builder().callTimeout(1, TimeUnit.SECONDS)
            .rateLimit(1, 1, TimeUnit.MINUTES).build()
        val finished = CountDownLatch(1)
        val failed = AtomicBoolean()
        try {
            client.newCall(request).execute().close()
            client.newCall(request).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { failed.set(true); finished.countDown() }
                override fun onResponse(call: Call, response: Response) { response.close(); finished.countDown() }
            })
            assertTrue("A cancelled source must not retain a minute-long rate wait", finished.await(5, TimeUnit.SECONDS))
            assertTrue(failed.get())
            assertEquals(1, server.requestCount)
        } finally {
            client.dispatcher.cancelAll(); client.dispatcher.executorService.shutdownNow(); client.connectionPool.evictAll()
            server.shutdown()
        }
    }

    @Test fun lateResponsesAfterRxUnsubscribeAreClosedInsteadOfBeingLeaked() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = AtomicBoolean()
        val request = GET("https://source.example/fixture")
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(object : ResponseBody() {
                    private val bytes = Buffer().writeUtf8("fixture")
                    override fun contentType() = null
                    override fun contentLength() = 7L
                    override fun source(): BufferedSource = bytes
                    override fun close() { closed.set(true); super.close() }
                }).build()
        }.build()
        val subscriber = object : Subscriber<Response>() {
            override fun onCompleted() = Unit
            override fun onError(e: Throwable) = Unit
            override fun onNext(response: Response) { response.close() }
        }
        val worker = Thread { client.newCall(request).asObservable().subscribe(subscriber) }
        try {
            worker.start()
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            subscriber.unsubscribe()
            release.countDown()
            worker.join(5000)
            assertFalse(worker.isAlive)
            assertTrue(closed.get())
        } finally {
            release.countDown(); subscriber.unsubscribe()
            client.dispatcher.cancelAll(); client.dispatcher.executorService.shutdownNow(); client.connectionPool.evictAll()
            worker.join(5000)
        }
    }
}
