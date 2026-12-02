package app.nlg.core.media

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * Film rolls of the app (docs/23): develop a roll (rewind), finish developing open images in the lab, continue after
 * app start, discard a roll. Develops via [DevelopService.develop] on its background scope,
 * the contact sheet of a roll comes from [PhotoExport].
 */
class RollService private constructor(
    context: Context,
    private val develop: DevelopService,
    private val export: PhotoExport,
    private val background: CoroutineScope,
) {
    private val store = develop.store
    private val resolver = context.applicationContext.contentResolver
    /** Film rolls (docs/23). */
    val rolls = RollStore(File(context.filesDir, "rolls"))

    /**
     * Newest capture with a recipe for the development space, like the gallery without images of undeveloped rolls;
     * null if there is none.
     */
    fun latestShot(): File? {
        val hidden = rolls.all().filter { it.state != Roll.State.DEVELOPED }.flatMap { it.shots }.toSet()
        return store.shots().firstOrNull { it.name !in hidden && runCatching { store.readRecipe(it) }.getOrNull() != null }
    }

    /** Progress in the lab per roll: developed, total. */
    private val _lab = MutableStateFlow<Map<String, Pair<Int, Int>>>(emptyMap())
    val lab: StateFlow<Map<String, Pair<Int, Int>>> = _lab

    /** Rewind (or full): roll into the lab and develop in the background; afterwards the contact sheet (docs/24). */
    fun developRoll(id: String) {
        // Writing the roll off the main thread; if it fails (storage full), the roll stays as it was
        background.launch {
            runCatching {
                rolls.toLab(id)
                finishRoll(id)
            }.onFailure { Log.w(TAG, "roll $id", it) }
        }
    }

    /** Develops the still open images of a roll in the lab (callable again after an app restart). */
    suspend fun finishRoll(id: String) {
        // Only one lab per roll: resumeLab on every onCreate (e.g. change of theme) otherwise started a second one,
        // every image was developed twice and a second contact sheet stayed orphaned
        if (!synchronized(running) { running.add(id) }) return
        try {
            develop.countedInBackground { labPass(id) }
        } finally {
            _lab.value = _lab.value - id
            synchronized(running) { running.remove(id) }
        }
    }

    /**
     * One lab pass: develop the open frames, then the contact sheet. If a frame or the sheet fails, the roll stays in
     * the lab and the next [resumeLab] tries again; after [MAX_LAB_ATTEMPTS] passes the roll is finished with the
     * frames that are developed ([labFinishes]). The pass is counted before the first frame: a frame that crashes the
     * process otherwise was developed again a few seconds after every start ([labGivesUp]).
     */
    private suspend fun labPass(id: String) {
        val roll = rolls.get(id) ?: return
        if (roll.state == Roll.State.DEVELOPED) return
        val attempts = rolls.labStarted(id).labAttempts - 1  // passes before this one
        val giveUp = labGivesUp(attempts)
        if (giveUp) Log.w(TAG, "roll $id: $attempts passes ended with the process, finished without developing")
        val dngs = roll.shots.map { File(store.shotsDir, it) }.filter { it.exists() }
        fun developed(dng: File) = runCatching { store.readRecipe(dng)?.developed?.get("jpeg") != null }.getOrDefault(false)
        var done = dngs.count(::developed)
        _lab.value = _lab.value + (id to (done to dngs.size))
        var failed = false
        for (dng in dngs) {
            if (giveUp || developed(dng)) continue
            runCatching { develop.develop(dng) }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                Log.w(TAG, "roll $id: ${dng.name} not developed", it)
                // Without the DNG or a readable recipe the frame can never be developed: no reason to retry.
                // Otherwise it kept the whole roll in the lab forever, and all its photos stayed invisible
                if (dng.exists() && runCatching { store.readRecipe(dng) }.getOrNull() != null) failed = true
            }
            done++
            _lab.value = _lab.value + (id to (done to dngs.size))
        }
        val current = rolls.get(id) ?: roll
        // The pass after a give-up that ended with the process too: finish the roll without a contact sheet
        suspend fun makeSheet(): Uri? = if (attempts > MAX_LAB_ATTEMPTS) null
        else runCatching { export.contactSheet(current, pending = true) }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            Log.w(TAG, "contact sheet $id", it)
            failed = true
        }.getOrNull()
        var sheet = if (failed) null else makeSheet()
        if (!labFinishes(failed, attempts)) {
            Log.w(TAG, "roll $id stays in the lab, next try at the next start")
            return
        }
        // Last pass after a failure: contact sheet of the frames that are developed
        if (failed && sheet == null) sheet = makeSheet()
        try {
            rolls.developed(id, sheet?.toString())
        } catch (t: Throwable) {
            sheet?.let { runCatching { resolver.delete(it, null, null) } }
            throw t
        }
        // Visible only now that the roll holds it
        sheet?.let { runCatching { store.finishPublish(it) }.onFailure { e -> Log.w(TAG, "contact sheet $id", e) } }
    }

    /** Rolls whose lab is running right now (finishRoll). */
    private val running = mutableSetOf<String>()

    /**
     * Continue developing rolls in the lab (app start). Returns true if a roll is in the lab; its pass is then already
     * counted in [DevelopService.backgroundInWork] (started undispatched), so a foreground service started afterwards
     * does not see 0 and stop at once.
     */
    fun resumeLab(): Boolean {
        val open = rolls.all().filter { it.state == Roll.State.IN_LAB }
        open.forEach { r ->
            background.launch(start = CoroutineStart.UNDISPATCHED) { runCatching { finishRoll(r.id) } }
        }
        return open.isNotEmpty()
    }

    /** Discard a roll: images (DNG, recipe, partial exposures, photos) and the roll itself. */
    suspend fun discardRoll(id: String) {
        val roll = rolls.get(id) ?: return
        roll.shots.forEach { store.delete(File(store.shotsDir, it)) }
        roll.contactSheet?.let { runCatching { resolver.delete(Uri.parse(it), null, null) } }
        rolls.delete(id)
    }

    companion object {
        private const val TAG = "nlg.develop"
        @Volatile private var instance: RollService? = null

        fun get(context: Context): RollService = instance ?: synchronized(this) {
            instance ?: DevelopService.get(context).let { d ->
                RollService(context.applicationContext, d, PhotoExport.get(context), d.background)
            }.also { instance = it }
        }
    }
}
