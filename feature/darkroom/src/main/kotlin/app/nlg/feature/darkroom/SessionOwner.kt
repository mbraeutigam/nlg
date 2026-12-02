package app.nlg.feature.darkroom

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lifetime of a native session, independent of Compose: opening, using and closing run one after another on
 * [worker] (parallelism 1), in its own scope instead of the screen's scope.
 *
 * - [open] opens in its own scope: if the caller cancels (screen left while the raw loads), opening still
 *   runs to the end; the session stays in the SessionOwner until [release] closes it.
 * - [withSession] uses the session from the caller's coroutine; [release] cancels those callers.
 * - [release] closes the session exactly once, on [worker] and only after the currently running block, even if the
 *   Compose scope has already ended. After that nobody accesses it anymore.
 */
internal class SessionOwner<S : Any>(private val worker: CoroutineDispatcher, private val closeSession: (S) -> Unit) {
    private val scope = CoroutineScope(SupervisorJob() + worker)

    // Read and written only on the worker (the worker runs serially, hence no lock)
    @Volatile private var session: S? = null
    @Volatile private var released = false

    // Callers of withSession; canceled on leaving
    private val users = mutableSetOf<Job>()
    private var leaving = false
    private var closing: Job? = null

    /** Opens the session with [block] on the worker; null if it was already closed. */
    suspend fun open(block: () -> S): S? {
        if (!scope.isActive) return null
        return scope.async {
            // Already left: do not open anymore, otherwise the session would only come into being after closing and stay open
            if (released) return@async null
            val s = block()
            session?.let(closeSession)  // a second open replaces the old session
            session = s
            s
        }.await()
    }

    /**
     * [block] with the open session on the worker; null while none is open. Never runs at the same time as
     * closing; after [release] the caller is canceled.
     */
    suspend fun <R> withSession(block: (S) -> R): R? {
        val caller = currentCoroutineContext()[Job]
        synchronized(users) {
            if (leaving) caller?.cancel(CancellationException("Session closed"))
            else if (caller != null) users += caller
        }
        try {
            currentCoroutineContext().ensureActive()
            return withContext(worker) { session?.let(block) }
        } finally {
            if (caller != null) synchronized(users) { users -= caller }
        }
    }

    /** Job without result that does not cancel with the screen (e.g. values to the session). */
    fun post(block: (S) -> Unit) {
        scope.launch { session?.let(block) }
    }

    /**
     * Leaving: cancel running callers of [withSession] and close the session on the worker. Calling it
     * several times closes only once; returns the job that closes.
     */
    fun release(): Job = synchronized(users) {
        closing?.let { return it }
        leaving = true
        users.toList().forEach { it.cancel(CancellationException("Session closed")) }
        users.clear()
        // ATOMIC and NonCancellable: closing runs in any case and to the end
        scope.launch(start = CoroutineStart.ATOMIC) {
            withContext(NonCancellable) {
                released = true
                val s = session
                session = null
                try {
                    s?.let(closeSession)
                } finally {
                    scope.cancel()  // later jobs no longer start
                }
            }
        }.also { closing = it }
    }
}
