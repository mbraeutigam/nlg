package app.nlg.core.camera

import java.util.TreeMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Capture data by sensor timestamp: merges image and result when the image arrives before its data.
 * Thread-safe (camera callback, worker thread and coroutines at the same time). Generic over the result type, so that
 * the class can be tested without Android.
 *
 * Eviction: above [softCapacity] entries the oldest timestamps drop out, except those from the protection
 * timestamp of [put] on (frames whose images are still in the ring buffer); these stay up to [hardCapacity] entries.
 */
class ResultsByTimestamp<R : Any>(private val softCapacity: Int, private val hardCapacity: Int = softCapacity) {
    private val lock = ReentrantLock()
    private val arrived = lock.newCondition()
    private val results = TreeMap<Long, R>()
    private val waiters = HashMap<Long, MutableList<CompletableDeferred<R>>>()

    /**
     * Stores [result] for [ts] and passes it on to waiters. [protectFrom]: entries from this timestamp on are
     * evicted only above [hardCapacity]. Determine the value beforehand, do not call out of the class under foreign locks.
     */
    fun put(ts: Long, result: R, protectFrom: Long = Long.MAX_VALUE) {
        val woken = lock.withLock {
            results[ts] = result
            while (results.size > softCapacity) {
                val k = results.firstKey()
                if (k >= protectFrom && results.size <= hardCapacity) break
                results.remove(k)
            }
            arrived.signalAll()
            waiters.remove(ts)
        }
        woken?.forEach { it.complete(result) }
    }

    operator fun get(ts: Long): R? = lock.withLock { results[ts] }

    operator fun contains(ts: Long): Boolean = lock.withLock { results.containsKey(ts) }

    /** Newest timestamp with data (for messages). */
    fun lastTimestamp(): Long? = lock.withLock { if (results.isEmpty()) null else results.lastKey() }

    /**
     * Results for all [timestamps], waiting at most [timeoutMs] in total; missing ones are null. Waiters are
     * served directly by [put], so nothing is lost if newer entries would meanwhile evict them.
     */
    suspend fun awaitAll(timestamps: List<Long>, timeoutMs: Long): List<R?> {
        val pending = lock.withLock {
            timestamps.map { ts ->
                results[ts]?.let { CompletableDeferred(it) }
                    ?: CompletableDeferred<R>().also { waiters.getOrPut(ts) { ArrayList(1) }.add(it) }
            }
        }
        try {
            withTimeoutOrNull(timeoutMs) { pending.forEach { it.await() } }
        } finally {
            lock.withLock {
                timestamps.forEachIndexed { k, ts ->
                    val list = waiters[ts] ?: return@forEachIndexed
                    list.remove(pending[k])
                    if (list.isEmpty()) waiters.remove(ts)
                }
            }
        }
        return pending.map { d -> if (d.isCompleted) d.await() else null }
    }

    /**
     * Blocking variant for a worker thread: waits without a polling loop at most [timeoutMs] for the
     * result for [ts]; null on timeout. Throws [InterruptedException] if the thread is interrupted.
     */
    fun awaitBlocking(ts: Long, timeoutMs: Long): R? {
        lock.withLock {
            var left = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            var r = results[ts]
            while (r == null && left > 0L) {
                left = arrived.awaitNanos(left)
                r = results[ts]
            }
            return r
        }
    }
}
