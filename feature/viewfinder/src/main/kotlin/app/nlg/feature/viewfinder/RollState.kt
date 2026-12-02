package app.nlg.feature.viewfinder

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.nlg.core.media.Roll
import app.nlg.core.media.RollService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Loaded film roll in the viewfinder (docs/23): reads, loads, rewinds and discards. Whether the roll currently applies
 * (simple mode pauses it) and which film it chooses is decided by [ViewfinderController].
 */
internal class RollState(private val service: RollService) {
    /** Loaded roll, as saved; null = none. */
    var loaded by mutableStateOf<Roll?>(null)
        private set

    /** Re-read the loaded roll. */
    suspend fun reload() {
        loaded = withContext(Dispatchers.IO) { service.rolls.loaded() }
    }

    /** Load a roll: film, length, push/pull for all images. */
    suspend fun load(film: String, output: String, length: Int, push: Double) {
        withContext(Dispatchers.IO) { service.rolls.load(film, output, length, push) }
    }

    /** Rewind: to the lab, develop (writing the roll on the IO threads). */
    suspend fun rewind(r: Roll) {
        withContext(Dispatchers.IO) { service.developRoll(r.id) }
        loaded = null
    }

    /** Discard: all images and the roll. */
    suspend fun discard(r: Roll) {
        service.discardRoll(r.id)
        loaded = null
    }
}
