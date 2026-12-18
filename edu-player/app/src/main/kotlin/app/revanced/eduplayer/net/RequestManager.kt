package app.revanced.eduplayer.net

import app.revanced.eduplayer.data.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.ArrayDeque
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Centralized AI request manager.
 *
 * Product requirement: the NVIDIA free tier is limited to **30 requests per minute**.
 * All AI traffic (model listing, availability probes, translation, dubbing TTS,
 * assistant calls, the content gate) must pass through this class so that:
 *
 *  - a sliding window enforces the RPM budget with a safety margin (27/min),
 *  - requests are queued and prioritized (user-initiated > foreground > background),
 *  - identical in-flight requests are de-duplicated,
 *  - HTTP 429 (with `Retry-After`), 5xx, timeouts and IO errors get exponential backoff,
 *  - queued requests can be cancelled before dispatch,
 *  - live counters feed the RPM widget in AI Settings.
 *
 * Nothing else in the app is allowed to call the AI API directly.
 */
class RequestManager(private val settings: SettingsRepository) {

    enum class Priority { HIGH, NORMAL, LOW }

    data class Stats(
        val requestsLastMinute: Int = 0,
        val queued: Int = 0,
        val inFlight: Int = 0,
        val totalRequests: Long = 0,
        val rateLimitHits: Long = 0,
        val lastError: String? = null,
    )

    data class LogEntry(val timeMs: Long, val key: String, val message: String)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        /** Hard product limit. */
        const val RPM_LIMIT = 30

        /** 10% safety margin below the hard limit. */
        const val EFFECTIVE_LIMIT = 27

        const val WINDOW_MS = 60_000L
        const val MAX_RETRIES = 4
        const val BASE_BACKOFF_MS = 1_000L
        const val MAX_BACKOFF_MS = 30_000L
        const val DEFAULT_TIMEOUT_MS = 30_000L
        const val MAX_LOG_ENTRIES = 50
    }

    class RateLimitException(message: String, val retryAfterMs: Long?) : IOException(message)
    class ServerException(val code: Int, message: String) : IOException(message)

    private data class Queued(
        val key: String,
        val priority: Priority,
        val attempt: Int,
        val enqueuedAt: Long,
        val dedupKey: String?,
        val block: suspend () -> Unit,
        val deferred: CompletableDeferred<Unit>,
    )

    private val queueLock = Any()
    private val queue = ArrayDeque<Queued>()

    /** Timestamps of dispatches inside the current rate window (epoch millis). */
    private val windowLock = Any()
    private val sentTimestamps = ArrayDeque<Long>()

    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<*>>()
    private val totalRequests = AtomicLong(0)
    private val rateLimitHits = AtomicLong(0)

    private val _stats = MutableStateFlow(Stats())
    val stats: StateFlow<Stats> = _stats

    private val _log = MutableStateFlow<List<LogEntry>>(emptyList())
    val log: StateFlow<List<LogEntry>> = _log

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    // region Public API

    /**
     * Executes [block] under the RPM budget.
     *
     * @param key stable identifier used for de-duplication and logging (e.g. "translate:videoId").
     * @param priority user-initiated work (HIGH) jumps the queue.
     * @param timeoutMs overall deadline for the attempt chain.
     * @param deduplicate when true, concurrent calls with the same [key] share one execution.
     */
    suspend fun <T> execute(
        key: String,
        priority: Priority = Priority.NORMAL,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        deduplicate: Boolean = true,
        block: suspend () -> T,
    ): T {
        val dedupKey = if (deduplicate) key else null
        if (dedupKey != null) {
            @Suppress("UNCHECKED_CAST")
            inFlight[dedupKey]?.let { existing ->
                // Reuse the in-flight call instead of burning RPM on a duplicate.
                return existing.await() as T
            }
        }

        val deferred = CompletableDeferred<T>()
        val unitDeferred = CompletableDeferred<Unit>()
        if (dedupKey != null) inFlight[dedupKey] = deferred

        val queued = Queued(
            key = key,
            priority = priority,
            attempt = 0,
            enqueuedAt = System.currentTimeMillis(),
            dedupKey = dedupKey,
            block = {
                try {
                    val result = kotlinx.coroutines.withTimeout(timeoutMs) { block() }
                    @Suppress("UNCHECKED_CAST")
                    (deferred as CompletableDeferred<Any?>).complete(result)
                    unitDeferred.complete(Unit)
                } catch (t: Throwable) {
                    deferred.completeExceptionally(t)
                    unitDeferred.completeExceptionally(t)
                    throw t
                }
            },
            deferred = unitDeferred,
        )

        enqueue(queued)

        try {
            return deferred.await()
        } catch (e: CancellationException) {
            // Caller went away: drop the queued entry if it never dispatched.
            cancelQueued(queued)
            if (dedupKey != null) inFlight.remove(dedupKey, deferred)
            throw e
        } finally {
            if (dedupKey != null) inFlight.remove(dedupKey, deferred)
        }
    }

    /** Executes a raw HTTP request through the budget pipeline. */
    suspend fun http(
        key: String,
        priority: Priority = Priority.NORMAL,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        request: Request,
        expectSuccess: Boolean = true,
    ): Response {
        return execute(key, priority, timeoutMs, deduplicate = true) {
            val call = client.newCall(request)
            try {
                val response = call.execute()
                when {
                    response.code == 429 -> {
                        val retryAfter = response.header("Retry-After")?.toLongOrNull()?.times(1000)
                        response.close()
                        rateLimitHits.incrementAndGet()
                        throw RateLimitException("HTTP 429 rate limited", retryAfter)
                    }
                    expectSuccess && !response.isSuccessful -> {
                        val body = response.body.string().take(300)
                        val code = response.code
                        response.close()
                        // 4xx other than 429 will not improve with retries.
                        if (code in 400..499) {
                            throw NonRetryableException(ServerException(code, "HTTP $code: $body"))
                        }
                        throw ServerException(code, "HTTP $code: $body")
                    }
                    else -> response
                }
            } catch (e: IOException) {
                if (e is RateLimitException || e is NonRetryableException) throw e
                throw e // transient: retried by the dispatcher
            }
        }
    }

    // endregion

    // region Queue machinery

    private class NonRetryableException(cause: Throwable) : IOException(cause)

    private fun enqueue(item: Queued) {
        synchronized(queueLock) {
            // Highest priority first, FIFO within the same priority.
            queue.addLast(item)
            val sorted = queue.sortedWith(compareBy({ -it.priority.ordinal }, { it.enqueuedAt }))
            queue.clear()
            sorted.forEach { queue.addLast(it) }
        }
        publishStats()
        dispatcherSignal()
    }

    private fun cancelQueued(item: Queued) {
        synchronized(queueLock) { queue.remove(item) }
        publishStats()
    }

    private var signal = CompletableDeferred<Unit>()

    private fun dispatcherSignal() {
        val s = synchronized(signal) { signal }
        if (!s.isCompleted) s.complete(Unit)
    }

    private suspend fun awaitSignal(): Unit = synchronized(signal) { signal }.await()

    init {
        // Single dispatcher: respects the sliding window, then hands off execution
        // to the pool so a slow call never blocks the queue.
        scope.launch {
            while (true) {
                val next = synchronized(queueLock) { queue.firstOrNull() }
                if (next == null) {
                    val s = synchronized(signal) {
                        if (queue.isNotEmpty()) null else CompletableDeferred<Unit>().also { signal = it }
                    }
                    s?.await()
                    continue
                }

                val waitMs = timeUntilSlot()
                if (waitMs > 0) {
                    delay(waitMs)
                    continue
                }

                val item = synchronized(queueLock) {
                    if (queue.isNotEmpty() && queue.first() == next) queue.removeFirst() else null
                } ?: continue

                recordDispatch()
                publishStats()

                scope.launch {
                    runAttempt(item)
                }
            }
        }
    }

    private suspend fun runAttempt(item: Queued) {
        try {
            item.block()
        } catch (c: CancellationException) {
            if (!item.deferred.isCompleted) item.deferred.completeExceptionally(c)
            return
        } catch (t: Throwable) {
            val attempt = item.attempt + 1
            val retryable = t !is NonRetryableException
            val canRetry = retryable && attempt <= MAX_RETRIES && !item.deferred.isCancelled

            if (canRetry) {
                val backoff = backoffFor(t, attempt)
                log(item.key, "attempt $attempt failed (${t.message}); retrying in ${backoff}ms")
                scope.launch {
                    delay(backoff)
                    if (!item.deferred.isCancelled) {
                        enqueue(item.copy(attempt = attempt))
                    } else {
                        item.deferred.completeExceptionally(t)
                    }
                }
            } else {
                log(item.key, "failed permanently: ${t.message}")
                if (!item.deferred.isCompleted) item.deferred.completeExceptionally(t)
            }
        } finally {
            publishStats()
        }
    }

    private fun backoffFor(t: Throwable, attempt: Int): Long {
        if (t is RateLimitException && t.retryAfterMs != null) {
            return t.retryAfterMs.coerceIn(BASE_BACKOFF_MS, MAX_BACKOFF_MS * 4)
        }
        val base = BASE_BACKOFF_MS * (1L shl (attempt - 1).coerceIn(0, 5))
        val jitter = (Math.random() * BASE_BACKOFF_MS).toLong()
        return (base + jitter).coerceAtMost(MAX_BACKOFF_MS)
    }

    // endregion

    // region Sliding window

    private fun timeUntilSlot(): Long {
        synchronized(windowLock) {
            val now = System.currentTimeMillis()
            while (sentTimestamps.isNotEmpty() && sentTimestamps.first() <= now - WINDOW_MS) {
                sentTimestamps.removeFirst()
            }
            return if (sentTimestamps.size < EFFECTIVE_LIMIT) {
                0L
            } else {
                (sentTimestamps.first() + WINDOW_MS - now + 1).coerceAtLeast(1L)
            }
        }
    }

    private fun recordDispatch() {
        synchronized(windowLock) {
            sentTimestamps.addLast(System.currentTimeMillis())
        }
        totalRequests.incrementAndGet()
    }

    private fun publishStats() {
        val queuedCount: Int
        synchronized(queueLock) { queuedCount = queue.size }
        val windowCount: Int
        synchronized(windowLock) {
            val now = System.currentTimeMillis()
            while (sentTimestamps.isNotEmpty() && sentTimestamps.first() <= now - WINDOW_MS) {
                sentTimestamps.removeFirst()
            }
            windowCount = sentTimestamps.size
        }
        _stats.value = Stats(
            requestsLastMinute = windowCount,
            queued = queuedCount,
            inFlight = inFlight.size,
            totalRequests = totalRequests.get(),
            rateLimitHits = rateLimitHits.get(),
            lastError = _log.value.lastOrNull()?.message,
        )
    }

    private fun log(key: String, message: String) {
        val entry = LogEntry(System.currentTimeMillis(), key, message)
        _log.value = (_log.value + entry).takeLast(MAX_LOG_ENTRIES)
    }

    // endregion

}
