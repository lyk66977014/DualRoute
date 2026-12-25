package com.dualroute.app.core

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ProbeCancellationTest {
    private class FakeConnection : HttpURLConnection(URL("https://example.invalid/")) {
        val released = CountDownLatch(1)
        val closes = AtomicInteger()
        override fun connect() {}
        override fun usingProxy() = false
        override fun disconnect() {
            closes.incrementAndGet()
            released.countDown()
        }
    }

    @Test fun cancellationClosesBlockedReadAndSkipsRemainingRequests() = runBlocking {
        val conn = FakeConnection()
        val reading = CompletableDeferred<Unit>()
        val opens = AtomicInteger()
        val job = launch(Dispatchers.IO) {
            repeat(3) {
                cancellableProbe({ opens.incrementAndGet(); conn }) {
                    reading.complete(Unit)
                    assertTrue(conn.released.await(4, TimeUnit.SECONDS))
                }
            }
        }
        withTimeout(3000) { reading.await() }
        withTimeout(3000) { job.cancelAndJoin() }
        assertEquals(1, conn.closes.get())
        assertEquals(1, opens.get())
    }

    @Test fun alreadyCancelledNeverOpens() = runBlocking {
        val opens = AtomicInteger()
        launch {
            cancel()
            cancellableProbe({ opens.incrementAndGet(); FakeConnection() }) { true }
        }.join()
        assertEquals(0, opens.get())
    }

    @Test fun normalAndFailedRequestsAlwaysDisconnect() = runBlocking {
        val first = FakeConnection()
        val second = FakeConnection()
        assertNull(cancellableProbe<Boolean>({ first }) { throw java.io.IOException() })
        assertEquals(true, cancellableProbe({ second }) { true })
        assertEquals(1, first.closes.get())
        assertEquals(1, second.closes.get())
    }
}
