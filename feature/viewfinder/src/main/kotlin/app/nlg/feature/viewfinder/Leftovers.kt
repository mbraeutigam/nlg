package app.nlg.feature.viewfinder

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.util.Log
import app.nlg.core.media.DevelopService
import app.nlg.core.media.Recipe
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Leftovers of a terminated process (e.g. killed by the system in the middle of capture or development): frames of a
 * series (`.burst`), intermediate files (`.tmp`) and captures whose development never finished. Only files last
 * modified before the start of this process are touched; those surely belong to no running capture.
 */
object Leftovers {
    /** Entry in the captures folder. */
    data class Entry(val name: String, val directory: Boolean, val modified: Long)

    /**
     * What is to be done: names to delete, DNGs to develop and series to rescue. Rescued DNGs are developed after
     * the rescue (they are not in [develop]).
     */
    data class Plan(val delete: List<String>, val develop: List<String>, val rescue: List<Rescue> = emptyList())

    /** `.burst` folder with a provisional recipe ([READY]): [frame] = existing release frame in it, null = none left. */
    data class Ready(val frame: String?)

    /**
     * Rescue of an interrupted capture: move [frame] (path in the folder [burst]) to [dng] or, with [frame] null, keep
     * the DNG that is already there; write the provisional recipe next to it; delete the folder.
     */
    data class Rescue(val burst: String, val dng: String, val frame: String?)

    /** Provisional recipe in the `.burst` folder, written at the handover from the camera to the processing. */
    const val READY = "ready.json"

    /** Content of [READY]: candidates for the release frame (paths in the folder, first existing wins) and the recipe. */
    fun readyJson(recipe: Recipe, frames: List<String>): String =
        JSONObject().put("frames", JSONArray(frames)).put("recipe", recipe.toJson()).toString(2)

    /**
     * Orphaned `.burst` folders without [READY] are deleted: the process died in the camera phase, and the last frame
     * can be half written. A DNG without recipe next to such a folder is an aborted merge and goes with it. A folder with
     * [READY] ([ready] returns non-null) holds a complete capture whose processing did not finish: it is rescued as a
     * single image from the release frame. If the recipe or the partial exposure (`<base>_mN.exp`) was already written,
     * only the folder is left over. [undeveloped] (only asked for DNGs): see [open].
     */
    fun plan(entries: List<Entry>, before: Long, ready: (String) -> Ready? = { null }, undeveloped: (String) -> Boolean): Plan {
        val names = entries.mapTo(HashSet()) { it.name }
        val old = entries.filter { it.modified < before }
        val oldNames = old.mapTo(HashSet()) { it.name }
        val delete = ArrayList<String>()
        val rescue = ArrayList<Rescue>()
        for (e in old) {
            when {
                e.name.endsWith(".tmp") -> delete += e.name
                e.directory && e.name.endsWith(".burst") -> {
                    val base = e.name.removeSuffix(".burst")
                    val dng = "$base.dng"
                    val partial = names.any { it.startsWith("${base}_m") && it.endsWith(".exp") }
                    val r = if ("$base.json" in names || partial) null else ready(e.name)
                    when {
                        r != null && r.frame != null -> rescue += Rescue(e.name, dng, r.frame)
                        r != null && dng in oldNames -> rescue += Rescue(e.name, dng, null)
                        else -> {
                            delete += e.name
                            if (dng in oldNames && "$base.json" !in names) delete += dng
                        }
                    }
                }
            }
        }
        val rescued = rescue.mapTo(HashSet()) { it.dng }
        val develop = old.filter {
            !it.directory && it.name.endsWith(".dng") && it.name !in delete && it.name !in rescued && undeveloped(it.name)
        }.map { it.name }
        return Plan(delete, develop, rescue)
    }

    /**
     * Open after a process death: own capture with recipe and without film roll that either has no developed JPEG
     * or has bokeh from the viewfinder or a module that reads the depth (haze) without a depth map (depth and second
     * development only run after the first JPEG).
     * The bokeh counts only with [bokehPossible] (bokeh in the engine, depth model loaded) and not if the
     * depth estimation has already failed: otherwise the photo would be developed again in vain on every start.
     */
    fun open(recipe: Recipe, depthMissing: Boolean, bokehPossible: Boolean): Boolean =
        recipe.capturedAt.isNotEmpty() && recipe.roll == null && (recipe.developed["jpeg"] == null ||
            bokehPossible && depthMissing && (recipe.bokeh != null || app.nlg.core.presets.ModuleDepth.needed(recipe.settings)) &&
            recipe.developed[DevelopService.DEPTH_FAILED] != true)

    /** Automatic developments per capture at most: a capture that crashes the process must not do so at every start. */
    const val MAX_AUTO_TRIES = 2

    /** Automatic tries per capture (DNG name to count), next to the captures; [DevelopService.develop] does not touch it. */
    const val AUTO_TRIES = "autodevelop.json"

    /**
     * Automatic development of the [open] captures with the saved [tries]: the names to develop now and the counts to
     * save BEFORE the development starts (a native crash or a kill by the system ends the process without a return).
     * Captures with [MAX_AUTO_TRIES] tries are skipped; they stay open for a manual development. Names that are no longer
     * open (developed, deleted) drop out, so a success resets the count.
     */
    fun autoDevelop(open: List<String>, tries: Map<String, Int>): Pair<List<String>, Map<String, Int>> {
        val now = open.filter { (tries[it] ?: 0) < MAX_AUTO_TRIES }
        val next = open.associateWith { (tries[it] ?: 0) + if (it in now) 1 else 0 }
        return now to next
    }

    /** Partial exposures (`.exp`) that nobody references and that were last modified before [before]. */
    fun orphanedExposures(entries: List<Entry>, before: Long, referenced: Set<String>): List<String> =
        entries.filter { !it.directory && it.name.endsWith(".exp") && it.modified < before && it.name !in referenced }
            .map { it.name }

    /**
     * File names that pending.json (`parts`) and the recipes (`exposures`) in [dir] reference; null if a JSON file there
     * is not readable: then nothing counts as orphaned.
     */
    fun exposureReferences(dir: File): Set<String>? {
        val refs = HashSet<String>()
        for (f in dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty()) {
            val o = runCatching { JSONObject(f.readText()) }.getOrNull() ?: return null
            for (key in listOf("parts", "exposures")) {
                val a = o.optJSONArray(key) ?: continue
                for (i in 0 until a.length()) when (val v = a.opt(i)) {
                    is JSONObject -> v.optString("file").takeIf { it.isNotEmpty() }?.let { refs += it }
                    is String -> refs += v
                }
            }
        }
        return refs
    }

    private fun readTries(dir: File): Map<String, Int> = runCatching {
        val o = JSONObject(File(dir, AUTO_TRIES).readText())
        o.keys().asSequence().associateWith { o.getInt(it) }
    }.getOrDefault(emptyMap())

    private fun writeTries(dir: File, tries: Map<String, Int>) {
        val file = File(dir, AUTO_TRIES)
        if (tries.isEmpty()) { file.delete(); return }
        val tmp = File.createTempFile("$AUTO_TRIES.", ".tmp", dir)
        try {
            java.io.FileOutputStream(tmp).use { out ->
                out.write(JSONObject(tries).toString().toByteArray())
                out.fd.sync()
            }
            check(tmp.renameTo(file)) { "cannot write $AUTO_TRIES" }
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    private val done = AtomicBoolean(false)
    private const val DAY_MS = 24 * 60 * 60 * 1000L

    /**
     * Process death between "recipe holds the URI" and [app.nlg.core.media.PhotoStore.finishPublish]: makes the
     * developed images that are still pending visible (one MediaStore query for all).
     */
    private fun finishPending(service: DevelopService, developed: List<String>) {
        if (developed.isEmpty()) return
        runCatching {
            val pending = service.store.pendingImageIds()
            if (pending.isEmpty()) return
            developed.map(Uri::parse)
                .filter { u -> runCatching { ContentUris.parseId(u) }.getOrNull()?.let { it in pending } == true }
                .forEach { u ->
                    runCatching { service.store.finishPublish(u) }
                        .onSuccess { Log.i("nlg.capture", "Leftovers: pending image $u published") }
                        .onFailure { Log.w("nlg.capture", "Leftovers: pending image $u not published", it) }
                }
        }.onFailure { Log.w("nlg.capture", "Leftovers: pending images not checked", it) }
    }

    /**
     * Once per process (blocking, not on the main thread): clean up, rescue interrupted captures and queue the
     * undeveloped. With [context] the development runs under [DevelopForegroundService], like a capture.
     */
    fun cleanUp(service: DevelopService, context: Context? = null) {
        if (!done.compareAndSet(false, true)) return
        val dir = service.store.shotsDir
        // Process start as time of day
        val start = System.currentTimeMillis() -
            (android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime())
        val entries = dir.listFiles().orEmpty().map { Entry(it.name, it.isDirectory, it.lastModified()) }
        val bokehPossible by lazy { app.nlg.core.engine.EngineFeatures.BOKEH && service.depthModelReady() }
        val readies = HashMap<String, JSONObject>()
        val developed = ArrayList<String>()  // developed images of the old captures (URIs from the recipes)
        val plan = plan(entries, start, ready = { burst ->
            runCatching { JSONObject(File(dir, "$burst/$READY").readText()) }.getOrNull()?.let { o ->
                readies[burst] = o
                val frames = o.optJSONArray("frames")
                val frame = (0 until (frames?.length() ?: 0)).map { frames!!.getString(it) }
                    .firstOrNull { File(dir, "$burst/$it").isFile }
                Ready(frame)
            }
        }) { name ->
            val dng = File(dir, name)
            runCatching { service.store.readRecipe(dng) }.getOrNull()
                ?.also { r -> (r.developed["jpeg"] as? String)?.let { developed += it } }
                ?.let { open(it, !service.hasDepth(dng), bokehPossible) } == true
        }
        if (plan.delete.isNotEmpty() || plan.develop.isNotEmpty() || plan.rescue.isNotEmpty()) {
            Log.i("nlg.capture", "Leftovers: ${plan.delete.size} deleted, ${plan.rescue.size} rescued, " +
                "${plan.develop.size} to develop")
        }
        // Orphaned partial exposures (process death between rename and pending.json, or a stale Capture that overwrote
        // pending.json): about 25 MB each. Only after a day and only if no file references them. Not if anything in the
        // folder changed in this process: a capture could be handing over parts from pending.json to its recipe
        val stamp = dir.lastModified()
        if (stamp < start) exposureReferences(dir)?.takeIf { dir.lastModified() == stamp }?.let { refs ->
            val orphans = orphanedExposures(entries, minOf(start, System.currentTimeMillis() - DAY_MS), refs)
            if (orphans.isNotEmpty()) Log.i("nlg.capture", "Leftovers: ${orphans.size} orphaned partial exposures deleted")
            orphans.forEach { File(dir, it).delete() }
        }
        plan.delete.forEach { File(dir, it).deleteRecursively() }
        finishPending(service, developed)
        val rescued = plan.rescue.mapNotNull { r ->
            runCatching {
                val recipe = Recipe.fromJson(readies.getValue(r.burst).getJSONObject("recipe"))
                val dng = File(dir, r.dng)
                // rename replaces a half-written merge result in one step; if it fails, nothing is lost
                if (r.frame != null) check(File(dir, "${r.burst}/${r.frame}").renameTo(dng)) { "cannot move ${r.frame}" }
                service.store.writeRecipe(dng, recipe)
                File(dir, r.burst).deleteRecursively()
                r.dng
            }.onFailure { Log.w("nlg.capture", "Leftovers: ${r.burst} not rescued", it) }.getOrNull()
        }
        val (develop, tries) = autoDevelop(plan.develop + rescued, readTries(dir))
        (plan.develop + rescued - develop.toSet()).forEach {
            Log.w("nlg.capture", "Leftovers: $it not developed automatically after $MAX_AUTO_TRIES tries")
        }
        // Count before developing; if the count cannot be saved, nothing is developed automatically
        if (runCatching { writeTries(dir, tries) }.onFailure { Log.w("nlg.capture", "Leftovers: tries not saved", it) }.isFailure)
            return
        develop.forEach { service.developInBackground(File(dir, it)) }
        if (develop.isNotEmpty() && context != null) DevelopForegroundService.start(context)
    }
}
