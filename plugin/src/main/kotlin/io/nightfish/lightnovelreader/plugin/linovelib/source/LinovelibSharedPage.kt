package io.nightfish.lightnovelreader.plugin.linovelib.source

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Shares one pending page load and keeps an accepted result. The first caller owns the load. */
internal class LinovelibSharedPage<T>(
    private val cacheMillis: Long,
    private val accepts: (T) -> Boolean,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    private data class Page<T>(val value: T, val storedAtMillis: Long)

    private val lock = Any()
    private var cached: Page<T>? = null
    private var inFlight: CompletableDeferred<T>? = null

    suspend fun load(allowCached: Boolean = true, fetch: suspend () -> T): T {
        while (true) {
            currentCoroutineContext().ensureActive()
            val (request, ownsFetch) = synchronized(lock) {
                if (allowCached) {
                    cached?.takeIf { nowMillis() - it.storedAtMillis < cacheMillis }?.let { return it.value }
                }
                val pending = inFlight
                if (pending != null) {
                    pending to false
                } else {
                    cached = null
                    CompletableDeferred<T>().also { inFlight = it } to true
                }
            }
            if (!ownsFetch) {
                try {
                    return request.await()
                } catch (_: CancellationException) {
                    // The next iteration lets an active waiter take over.
                    continue
                }
            }

            var page: Page<T>? = null
            val result = runCatching {
                val value = fetch()
                val valid = accepts(value)
                currentCoroutineContext().ensureActive()
                if (valid) page = Page(value, nowMillis())
                value
            }
            synchronized(lock) {
                cached = page
                inFlight = null
            }
            result.fold(request::complete, request::completeExceptionally)
            return result.getOrThrow()
        }
    }
}
