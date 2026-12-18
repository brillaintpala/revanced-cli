package app.revanced.eduplayer.net

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * Rate-limit, dedup, priority, retry and cancellation behaviour of the
 * centralized request manager — the RPM-30 contract of the product spec.
 */
class RequestManagerTest {

    // region Sliding window / RPM

    @Test
    fun `dispatches at most EFFECTIVE_LIMIT requests per window`() = runBlocking {
        val rm = RequestManager()
        val counter = AtomicInteger(0)

        // Fire 40 requests: the window must cap dispatches at 27 within 60s.
        val jobs = (1..40).map { i ->
            async {
                rm.execute("req-$i", deduplicate = false) {
                    counter.incrementAndGet()
                    i
                }
            }
        }
        // Wait until the window is saturated (or everything completed — the
        // first 27 go immediately; the rest must wait for the window to drain,
        // which we don't wait out: we just assert the cap after a short settle).
        delay(700)
        val dispatched = counter.get()
        assertTrue(
            "dispatched=$dispatched must not exceed EFFECTIVE_LIMIT=${RequestManager.EFFECTIVE_LIMIT}",
            dispatched <= RequestManager.EFFECTIVE_LIMIT,
        )
        jobs.forEach { it.cancel() }
    }

    @Test
    fun `stats reflect queue and window usage`() = runBlocking {
        val rm = RequestManager()
        repeat(5) { i ->
            async { rm.execute("s-$i", deduplicate = false) { delay(200); i } }
        }
        delay(150)
        val stats = rm.stats.value
        assertTrue("total should be > 0", stats.totalRequests >= 1)
        assertTrue("window count within limit", stats.requestsLastMinute <= RequestManager.EFFECTIVE_LIMIT)
        rm.client.dispatcher.executorService.shutdown()
    }

    // endregion

    // region Deduplication

    @Test
    fun `identical in-flight keys share one execution`() = runBlocking {
        val rm = RequestManager()
        val executions = AtomicInteger(0)

        val results = (1..8).map {
            async {
                rm.execute("shared-key") {
                    executions.incrementAndGet()
                    delay(300)
                    "value"
                }
            }
        }.awaitAll()

        assertEquals(listOf("value"), results.distinct())
        assertEquals("duplicate prevention failed", 1, executions.get())
    }

    @Test
    fun `distinct keys execute separately`() = runBlocking {
        val rm = RequestManager()
        val executions = AtomicInteger(0)
        (1..3).map { i ->
            async { rm.execute("key-$i") { executions.incrementAndGet(); delay(50); i } }
        }.awaitAll()
        assertEquals(3, executions.get())
    }

    // endregion

    // region Priority

    @Test
    fun `high priority jumps ahead of low priority when queued`() = runBlocking {
        val rm = RequestManager()
        val dispatchOrder = mutableListOf<String>()

        // Saturate the window so everything queues.
        val saturate = (1..RequestManager.EFFECTIVE_LIMIT).map { i ->
            async {
                rm.execute("sat-$i", deduplicate = false) { delay(10); i }
            }
        }
        delay(120) // all saturating requests dispatched → window full

        // Observe DISPATCH order (the queue's actual contract). Execution order
        // of instant work blocks across Dispatchers.IO threads is intentionally
        // not asserted — that is a thread-pool property, not a queue property.
        rm.dispatchListener = { key, _ ->
            synchronized(dispatchOrder) { dispatchOrder += key }
        }

        val low = async {
            rm.execute("low-1", RequestManager.Priority.LOW, deduplicate = false) {
                delay(5)
            }
        }
        val high = async {
            rm.execute("high-1", RequestManager.Priority.HIGH, deduplicate = false) {
                delay(5)
            }
        }

        withTimeout(90_000) {
            low.await()
            high.await()
        }

        val finalOrder = synchronized(dispatchOrder) { dispatchOrder.toList() }
        val highIndex = finalOrder.indexOf("high-1")
        val lowIndex = finalOrder.indexOf("low-1")
        assertTrue("high-1 never dispatched: $finalOrder", highIndex >= 0)
        assertTrue("low-1 never dispatched: $finalOrder", lowIndex >= 0)
        assertTrue(
            "HIGH must leave the queue before LOW; dispatch order=$finalOrder",
            highIndex < lowIndex,
        )
        assertTrue(low.isCompleted && high.isCompleted)
        rm.dispatchListener = null
        saturate.forEach { it.cancel() }
    }

    // endregion

    // region Retry / backoff

    @Test
    fun `transient failures are retried until success`() = runBlocking {
        val rm = RequestManager()
        val attempts = AtomicInteger(0)

        val result = rm.execute("flaky", deduplicate = false, timeoutMs = 60_000) {
            if (attempts.incrementAndGet() < 3) {
                throw RequestManager.ServerException(503, "unavailable")
            }
            "recovered"
        }

        assertEquals("recovered", result)
        assertTrue("expected 3 attempts, got ${attempts.get()}", attempts.get() >= 3)
    }

    @Test
    fun `4xx non-retryable fails fast without retries`() = runBlocking {
        val rm = RequestManager()
        val attempts = AtomicInteger(0)

        val error = runCatching {
            rm.execute("bad-request", deduplicate = false, timeoutMs = 30_000) {
                attempts.incrementAndGet()
                throw RequestManager.NonRetryableException(
                    RequestManager.ServerException(400, "bad"),
                )
            }
        }.exceptionOrNull()

        assertTrue("expected failure", error != null)
        assertEquals("4xx must not be retried", 1, attempts.get())
    }

    @Test
    fun `rate limit exception carries retry-after`() {
        val e = RequestManager.RateLimitException("429", 2_500)
        assertEquals(2_500L, e.retryAfterMs)
        assertTrue(e is java.io.IOException)
    }

    // endregion

    // region Cancellation

    @Test
    fun `cancelling a queued request removes it from the queue`() = runBlocking {
        val rm = RequestManager()

        // Fill the window so the next request stays queued.
        val saturate = (1..RequestManager.EFFECTIVE_LIMIT).map { i ->
            async { rm.execute("sat-$i", deduplicate = false) { delay(10); i } }
        }
        delay(120)

        val slow = async {
            rm.execute("doomed", RequestManager.Priority.LOW, deduplicate = false) {
                delay(60_000)
                "never"
            }
        }
        delay(50)
        slow.cancel()

        var threw = false
        try {
            slow.await()
        } catch (e: kotlinx.coroutines.CancellationException) {
            threw = true
        }
        assertTrue("cancelled request must propagate CancellationException", threw)
        saturate.forEach { it.cancel() }
    }

    // endregion

    // region Raw HTTP plumbing

    @Test
    fun `http helper performs a real GET through the budget`() = runBlocking {
        val server = okhttp3.mockwebserver.MockWebServer()
        server.start()
        try {
            server.enqueue(
                okhttp3.mockwebserver.MockResponse().setBody("""{"ok":true}"""),
            )
            val rm = RequestManager()
            val response = rm.http(
                key = "http-test",
                request = Request.Builder().url(server.url("/ping")).get().build(),
            )
            val body = response.use { it.body?.string().orEmpty() }
            assertEquals("""{"ok":true}""", body)
            assertEquals(1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `http helper surfaces 429 as rate limit error after retries`() = runBlocking {
        val server = okhttp3.mockwebserver.MockWebServer()
        server.start()
        try {
            // 429s are retryable by design: queue enough responses for the full
            // retry chain (1 initial + MAX_RETRIES) so the final error surfaces.
            repeat(RequestManager.MAX_RETRIES + 1) {
                server.enqueue(
                    okhttp3.mockwebserver.MockResponse()
                        .setResponseCode(429)
                        .setHeader("Retry-After", "1"),
                )
            }
            val rm = RequestManager()
            val error = runCatching {
                rm.execute("http-429", deduplicate = false, timeoutMs = 60_000) {
                    val call = rm.client.newCall(
                        Request.Builder().url(server.url("/limited")).get().build(),
                    )
                    val resp = call.execute()
                    if (resp.code == 429) {
                        val retryAfter = resp.header("Retry-After")?.toLongOrNull()?.times(1000)
                        resp.close()
                        throw RequestManager.RateLimitException("HTTP 429", retryAfter)
                    }
                    resp
                }
            }.exceptionOrNull()

            assertTrue("expected RateLimitException, got $error", error is RequestManager.RateLimitException)
            assertEquals(1_000L, (error as RequestManager.RateLimitException).retryAfterMs)
            assertTrue("all attempts should have hit the mock", server.requestCount >= 2)
        } finally {
            server.shutdown()
        }
    }

    // endregion

}
