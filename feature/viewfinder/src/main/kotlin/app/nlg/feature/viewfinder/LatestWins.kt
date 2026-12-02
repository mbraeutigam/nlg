package app.nlg.feature.viewfinder

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Runs jobs one after another; what arrives during a job waits, and of the waiting ones only the
 * newest remains (docs/17 §4.2). A running job is not canceled. This way no baking piles up when swiping over the
 * preset bar: after the running one the most recently desired look comes immediately.
 */
class LatestWins(scope: CoroutineScope) {
    private val jobs = Channel<suspend () -> Unit>(Channel.CONFLATED)

    init {
        scope.launch {
            for (job in jobs) {
                try {
                    job()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The job reports errors itself; the worker keeps running
                }
            }
        }
    }

    fun submit(job: suspend () -> Unit) {
        jobs.trySend(job)
    }
}
