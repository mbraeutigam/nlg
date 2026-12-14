package app.nlg.feature.viewfinder

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.nlg.core.design.SceneLight
import app.nlg.core.engine.Viewfinder
import app.nlg.core.engine.RecipeSettings
import app.nlg.core.lookui.forOtherFilm
import app.nlg.core.lookui.handOverEffects
import app.nlg.core.lookui.isMono
import app.nlg.core.lookui.monoEffectsOn
import app.nlg.core.lookui.onlyEffects
import app.nlg.core.lookui.SpecialEffect
import app.nlg.core.lookui.withOutputValues
import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.EffectLabel
import app.nlg.core.presets.FilmFamilies
import app.nlg.core.presets.FilmLibrary
import app.nlg.core.presets.UserPreset
import kotlinx.coroutines.CoroutineScope


/**
 * Choice in the viewfinder (film, output, light, filter, blocks, controls), shared by simple and full view (docs/14 §1):
 * what is set in one applies in the other. Lives as long as the viewfinder.
 */
class FilmState(private val c: ViewfinderController, private val scope: CoroutineScope,
                private val memory: LookMemory? = null) {
    var selected by mutableStateOf<String?>(null)
    var output by mutableStateOf<String?>(null)
    var light by mutableStateOf(SceneLight.AUTO)
    var filter by mutableStateOf<String?>(null)
    var aging by mutableStateOf<String?>(null)
    var cross by mutableStateOf(false)
    var adjustments by mutableStateOf(Adjustments())
    var userPreset by mutableStateOf<String?>(null)
    var settings by mutableStateOf<Viewfinder.FilmSettings?>(null)
    /** Active effect recipe (docs/51 §2.2); the controller holds it for the capture. */
    var effects: EffectLabel? by c::effects
    var error by mutableStateOf<String?>(null)
    var baking by mutableStateOf(false)

    /** Effects that the last film change switched off because they need a black-and-white image (for the hint). */
    var monoOff by mutableStateOf(emptyList<SpecialEffect>())

    /** Baking one after another, intermediate requests are dropped (docs/17 §4.2). */
    private val worker = LatestWins(scope)

    /** Remember strength per film (docs/27 §5): only via the control in the carousel, not from the factory (dice, controls). */
    var rememberStrength = true

    /** Counts up when the own presets change (re-read the preset bar). */
    var presetsVersion by mutableStateOf(0)
        private set

    fun presetsChanged() { presetsVersion++ }

    /** State of the look (for undo and "Vorher" (before) of the factory, docs/15 §3.2). */
    data class Snapshot(val selected: String?, val output: String?, val light: SceneLight, val filter: String?,
                        val aging: String?, val cross: Boolean, val adjustments: Adjustments, val userPreset: String?,
                        val settings: Viewfinder.FilmSettings?, val effects: EffectLabel? = null)

    fun snapshot() = Snapshot(selected, output, light, filter, aging, cross, adjustments, userPreset, settings, effects)

    /** Restore the state: rebake the look, then set the controls exactly so. */
    fun restore(s: Snapshot, filmGrain: Boolean = false) {
        selected = s.selected
        output = s.output
        light = s.light
        filter = s.filter
        aging = s.aging
        cross = s.cross
        adjustments = s.adjustments
        userPreset = s.userPreset
        effects = s.effects
        apply(then = s.settings, filmGrain = filmGrain)
    }

    /** What stays of the controls when a look is baked anew without explicit values (docs/51 §3.1). */
    enum class Keep {
        /** Nothing: the film's values (first start, "Neu" (new), reset to the film). */
        NOTHING,
        /** Another film (also from the preset bar): only the effects. */
        EFFECTS,
        /** Another speed of the film: exposure, push, contrast, shadows, strength and the effects. */
        SPEED,
        /** Same film with another filter, light, output, cross or ageing: all controls; a new output replaces only its own values. */
        ALL,
    }

    /** Film and output that the current [settings] belong to: (film, output, cross). */
    private var baked: Triple<String?, String?, Boolean>? = null

    /** A look that is being baked: where its controls come from when it is done. */
    private class Pending(val look: Triple<String?, String?, Boolean>, val then: Viewfinder.FilmSettings?, val keep: Keep,
                          val filmGrain: Boolean = false) {
        /** Controls that the user moved during the baking; they win over everything else. */
        var moved: Map<String, Float> = emptyMap()
    }

    /** The newest look that is not finished yet. */
    private var pending: Pending? = null

    /** Counts the requests; only the newest one ends [pending]. */
    private var requests = 0

    // A new baking does not cancel a running one; the last choice wins, requests in between are dropped
    fun apply(then: Viewfinder.FilmSettings? = null, keep: Keep = Keep.NOTHING, filmGrain: Boolean = false) {
        adjustments = fitting(adjustments, output)
        val wish = listOf(selected, output, light, filter, aging, cross, adjustments)
        val id = selected
        val adj = adjustments
        val out = output
        val cct = light.cctK
        val filters = listOfNotNull(filter)
        val age = aging
        val crossed = cross
        val look = Triple(id, out, crossed)
        baking = id != null
        // Same film changed once more before it was ready: the first request still says where the controls come from
        val p = pending?.takeIf { keep == Keep.ALL && it.look.first == id } ?: Pending(look, then, keep, filmGrain)
        pending = p
        val request = ++requests
        worker.submit {
            val current = { listOf(selected, output, light, filter, aging, cross, adjustments) == wish }
            runCatching { c.selectFilm(id, out, cct, filters, age, crossed, adj) }
                .onSuccess {
                    if (current()) {
                        // Current values, including controls moved during the baking
                        val now = settings
                        val stay = p.keep != Keep.NOTHING && now != null && it != null
                        // Remembered look at start (filmGrain): the grain comes from the film, not from the remembered state
                        val restored = p.then?.let { t -> if (p.filmGrain && it != null) t.copy(grain = it.grain) else t }
                            ?.let { t -> if (p.look == look || it == null) t else withOutputValues(t, it) }
                        val next = (restored ?: if (stay && p.keep == Keep.ALL && baked?.first == id) {
                            if (baked == look) now else withOutputValues(now!!, it!!)
                        } else if (now != null && p.keep == Keep.SPEED) {
                            // The grain comes from the new film
                            it?.copy(ev = now.ev, push = now.push, contrast = now.contrast, shadows = now.shadows, strength = now.strength)
                        } else it?.let { d ->
                            // Freshly baked: strength that last applied for this film (docs/27 §5)
                            id?.let { memory?.strength(it) }?.takeIf { v -> kotlin.math.abs(v - 1f) >= 0.001f }?.let { v -> d.copy(strength = v) } ?: d
                        })?.let { withMoved(it, p.moved) }
                        // Same film and output: the user may have chosen the effect on purpose, no check for black and white
                        val full = if (stay && restored == null)
                            handOverEffects(now!!, next!!, mono = baked == look || c.filmLibrary.isMono(id, c.filmLibrary.outputKind(out)),
                                borrowed = effects?.borrowed.orEmpty()) else next
                        if (stay && restored == null) monoOff = monoEffectsOn(now!!) - monoEffectsOn(full!!).toSet()
                        settings = full
                        full?.let(c::setFilmSettings)
                        baked = look
                        error = null
                    }
                }
                .onFailure { error = it.message; settings = null }
            if (current()) baking = false
            if (request == requests) pending = null
        }
    }

    /** [a] without the blocks that need black-and-white paper if [output] is none. */
    private fun fitting(a: Adjustments, output: String?): Adjustments = if (c.filmLibrary.outputKind(output).isPaper) a
        else a.copy(modules = a.modules.filterNot { c.filmLibrary.module(it)?.paperOnly == true })

    fun choose(id: String?) {
        if (id == null) { filter = null; aging = null }
        userPreset = null
        effects = null
        adjustments = Adjustments()
        selected = id
        val film = id?.let { c.filmLibrary.film(it) }
        if (film == null || film.crossOutputs.isEmpty()) cross = false
        output = film?.let { if (cross) it.crossOutputs.first() else it.defaultOutput }
        apply()
    }

    /**
     * Different film in the Presets Factory (docs/15 §3.1, docs/51 §3.1): light, filter, aging and the effects stay, the
     * film's own adjustments (groups, baked values) and output are new.
     */
    fun switchFilm(id: String) {
        val film = c.filmLibrary.film(id)
        userPreset = null
        selected = id
        if (film.crossOutputs.isEmpty()) cross = false
        output = if (cross) film.crossOutputs.first() else film.defaultOutput
        adjustments = adjustments.forOtherFilm()
        apply(keep = Keep.EFFECTS)
    }

    /**
     * Different sensitivity of the same family (ISO gesture on the preset pill, docs/17 §3.1): only the film changes.
     * Output (if the film has it), light, filter, aging, cross, adjustments, exposure, push, contrast, shadows,
     * strength and the effects stay, the rest (with the grain) comes from the new film.
     * Not for own presets.
     */
    fun chooseSpeed(id: String) {
        if (userPreset != null || selected == id) return
        selectKeeping(id)
        noteFamily(id, null)
        apply(keep = Keep.SPEED)
    }

    /**
     * Different film, the rest of the look stays (dice of the look card): output if the film has it, cross, light,
     * filter, aging, adjustments and the effects. The other controls are baked new; the caller sets them afterwards.
     */
    fun switchFilmKeeping(id: String) {
        userPreset = null
        selectKeeping(id)
        apply(keep = Keep.EFFECTS)
    }

    private fun selectKeeping(id: String) {
        val film = c.filmLibrary.film(id)
        selected = id
        if (film.crossOutputs.isEmpty()) cross = false
        if (output !in film.outputs && !(cross && output in film.crossOutputs))
            output = if (cross) film.crossOutputs.first() else film.defaultOutput
    }

    /** Look of the choice with film [id] instead of the chosen one (pre-baking of the ISO gesture); null without output. */
    fun lookWith(id: String): FilmSelection? =
        output?.let { FilmSelection(id, it, light.cctK, listOfNotNull(filter), aging, cross, adjustments) }

    /** The pure film with its default output, without effects, light or cross (first start, "Neu" (new), reset to the film). */
    fun choosePlain(id: String) {
        noteFamily(selected, userPreset)
        filter = null
        aging = null
        cross = false
        light = SceneLight.AUTO
        choose(id)
    }

    /**
     * Film of the preset bar (docs/51 §3.1): as [choosePlain], but the effects stay, also the recipe with its borrowed
     * values. The effects of an own preset belong to it: after one the film comes pure.
     */
    fun chooseFilm(id: String) {
        if (userPreset != null) return choosePlain(id)
        noteFamily(selected, null)
        val look = barLook(id)
        selected = id
        output = look.output
        light = SceneLight.AUTO
        cross = false
        adjustments = look.adjustments
        apply(keep = Keep.EFFECTS)
    }

    /** Look that [chooseFilm] bakes for film [id]; the preset bar bakes it in advance. */
    fun barLook(id: String): FilmSelection {
        val plain = c.plainLook(id)
        return if (userPreset != null) plain
            else barSelection(plain, filter, aging, fitting(adjustments, plain.output))
    }

    /** Film that the bar entry [entry] shows: the last chosen member of its family, otherwise itself. */
    fun carouselMember(entry: FilmLibrary.Film): FilmLibrary.Film =
        FilmFamilies.shownMember(entry, memory?.familyMember(entry.id), c.filmLibrary.films)

    /** Remembers [id] as the chosen member of its family; user presets and the representative itself are not stored. */
    private fun noteFamily(id: String?, preset: String?) {
        if (id == null || preset != null) return
        val lib = c.filmLibrary
        val base = lib.variantBase(id)?.id ?: id
        val entry = lib.carouselFilmFor(base) ?: return
        memory?.setFamilyMember(entry.id, base.takeIf { it != entry.id })
    }

    fun chooseUser(p: UserPreset) {
        noteFamily(selected, userPreset)
        selected = p.film
        output = p.output
        light = SceneLight.of(p.cctK)
        filter = p.filters.firstOrNull()
        aging = p.aging
        cross = p.cross
        adjustments = p.adjustments
        userPreset = p.id
        effects = p.effects
        baking = true
        val look = Triple<String?, String?, Boolean>(p.film, p.output, p.cross)
        val own = Pending(look, p.settings.takeIf { it.isNotEmpty() }?.let(RecipeSettings::fromNamed), Keep.NOTHING)
        pending = own
        val request = ++requests
        worker.submit {
            if (userPreset != p.id) return@submit  // meanwhile chosen differently
            runCatching { c.selectUserPreset(p) }
                .onSuccess {
                    if (userPreset == p.id) {
                        settings = it?.let { s -> withMoved(s, own.moved) }
                        if (own.moved.isNotEmpty()) settings?.let(c::setFilmSettings)
                        baked = look
                        error = null
                    }
                }
                .onFailure { error = it.message; settings = null }
            if (userPreset == p.id) baking = false
            if (request == requests) pending = null
        }
    }

    fun change(s: Viewfinder.FilmSettings) {
        settings?.let { o ->
            pending?.let { it.moved += movedControls(o, s) }
            if (s.strength != o.strength && rememberStrength) selected?.let { memory?.setStrength(it, s.strength) }  // per film (docs/27 §5)
        }
        settings = s
        c.setFilmSettings(s)
    }

    /**
     * The simple view always has a film (docs/14 §2): the last chosen look (docs/22 §2), otherwise the
     * default film. A film deleted in the meantime falls back to the default, a deleted own preset only from
     * the origin (the values stay).
     */
    fun ensureFilm() {
        if (selected != null) return
        val lib = c.filmLibrary
        val saved = memory?.load()?.takeIf { s ->
            lib.films.any { it.id == s.selected } && (s.output == null || lib.outputs.any { it.id == s.output })
        }
        if (saved == null) {
            choosePlain(lib.defaultFilm)
            return
        }
        restore(saved.copy(userPreset = saved.userPreset?.takeIf { id -> lib.userPresets.all().any { it.id == id } },
            filter = saved.filter?.takeIf { f -> lib.filters.any { it.id == f } },
            aging = saved.aging?.takeIf { a -> lib.agings.any { it.id == a } }), filmGrain = saved.userPreset == null)
    }

    /**
     * Values of the look without quick access (docs/22 §5): those of the own preset, otherwise the film's default values.
     * null without film.
     */
    private fun quickBase(s: Snapshot): Viewfinder.FilmSettings? {
        if (s.selected == null) return null
        val own = s.userPreset?.let { id -> c.filmLibrary.userPresets.all().firstOrNull { it.id == id } }?.settings?.takeIf { it.isNotEmpty() }
            ?.let(RecipeSettings::fromNamed)
        return own ?: c.filmDefaults?.takeIf { s.selected == selected }
    }

    /**
     * [s] with brightness, shadows and color temperature of the look instead of the values from quick access. The
     * color temperature is in the blue of the lab filtration (scan) or of the printing light (print).
     */
    fun withoutQuick(s: Snapshot): Snapshot {
        val st = s.settings ?: return s
        val base = quickBase(s) ?: return s
        return s.copy(settings = st.copy(ev = base.ev, shadows = base.shadows,
            filtrationCc = listOf(st.filtrationCc[0], st.filtrationCc[1], base.filtrationCc[2]),
            printerPoints = listOf(st.printerPoints[0], st.printerPoints[1], base.printerPoints[2])))
    }

    /** Quick access (brightness, shadows, color temperature) back to the look's values – when opening and leaving the viewfinder. */
    fun resetQuick() {
        val now = settings ?: return
        val reset = withoutQuick(snapshot()).settings ?: return
        if (reset != now) change(reset)
    }

    /**
     * Remember the look for the next start (when leaving the viewfinder or app); [s] instead of the current one, e.g. the
     * starting point of the factory. Brightness and shadows from quick access are not remembered (docs/22 §5).
     */
    fun remember(s: Snapshot = snapshot()) {
        noteFamily(s.selected, s.userPreset)
        memory?.save(withoutQuick(s))
    }
}

/** Controls of [s] that differ from [old], by name. */
internal fun movedControls(old: Viewfinder.FilmSettings, s: Viewfinder.FilmSettings): Map<String, Float> {
    val before = RecipeSettings.toNamed(old)
    return RecipeSettings.toNamed(s).filter { (k, v) -> before[k] != v }
}

/** [s] with the [moved] controls on top. */
internal fun withMoved(s: Viewfinder.FilmSettings, moved: Map<String, Float>): Viewfinder.FilmSettings =
    if (moved.isEmpty()) s else RecipeSettings.fromNamed(RecipeSettings.toNamed(s) + moved)

/** The [plain] film of the preset bar with the effects of the current look: [filter], [aging] and the effect blocks in [adjustments]. */
internal fun barSelection(plain: FilmSelection, filter: String?, aging: String?, adjustments: Adjustments): FilmSelection =
    plain.copy(look = plain.look.copy(filters = listOfNotNull(filter), aging = aging, adjustments = adjustments.onlyEffects()))
