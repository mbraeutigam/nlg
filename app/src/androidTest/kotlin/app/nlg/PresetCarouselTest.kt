package app.nlg

import android.Manifest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.nlg.core.engine.get
import app.nlg.core.settings.AppSettings
import app.nlg.core.settings.Horizon
import app.nlg.core.settings.SettingsRepository
import app.nlg.feature.viewfinder.ViewfinderController
import app.nlg.feature.viewfinder.ViewfinderDiagnostics
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import kotlin.math.abs

/** Preset carousel (docs/17 §6): tapping without intermediate states, swiping follows the center, neighbors prebaked. */
@RunWith(AndroidJUnit4::class)
class PresetCarouselTest {
    @get:Rule(order = 0)
    val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    /** Without horizon (the sensor angle otherwise never lets Compose settle), simple view at start. */
    @get:Rule(order = 1)
    val settings = object : ExternalResource() {
        private val repo = SettingsRepository.get(InstrumentationRegistry.getInstrumentation().targetContext)
        private val look = InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences("nlg_ui", android.content.Context.MODE_PRIVATE)
        private var before: AppSettings? = null
        private var families: Map<String, String> = emptyMap()
        private fun familyKeys() = look.all.filterKeys { it.startsWith("family_") }
        override fun before() {
            before = repo.current
            runBlocking { repo.update { it.copy(horizon = Horizon.OFF) } }
            families = familyKeys().mapValues { it.value as String }
            look.edit().apply { families.keys.forEach(::remove) }.commit()
        }
        override fun after() {
            before?.let { b -> runBlocking { repo.update { b } } }
            look.edit().apply {
                familyKeys().keys.forEach(::remove)
                families.forEach { (k, v) -> putString(k, v) }
            }.commit()
        }
    }

    @get:Rule(order = 2)
    val plain = PlainLookRule()

    @get:Rule(order = 3)
    val compose = createAndroidComposeRule<MainActivity>()

    private fun started(): ViewfinderController {
        compose.waitUntil(30_000) { (ViewfinderDiagnostics.active?.stats()?.frames ?: 0L) > 10 &&
            ViewfinderDiagnostics.active?.selectedFilm != null }
        val c = ViewfinderDiagnostics.active!!
        // A first bake without light metering is repeated immediately; that would otherwise count as an additional film change
        compose.waitUntil(10_000) { c.bakedCct != null && !c.bakedWithoutLight }
        return c
    }

    /** Device strongly heated (SEVERE or more): then the viewfinder deliberately does not prebake (docs/17 §4.3). */
    private fun hot(): Boolean {
        val power = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(android.os.PowerManager::class.java)
        return power.currentThermalStatus >= android.os.PowerManager.THERMAL_STATUS_SEVERE
    }

    /** Position of the entry in the center from the accessibility info (German "Name, n von m", i.e. "name, n of m"). */
    private fun centerPosition(): Pair<String, Int> {
        val state = compose.onNodeWithTag("preset_carousel").fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.StateDescription).orEmpty()
        val name = state.substringBeforeLast(",")
        val n = Regex("""(\d+)\D+\d+$""").find(state)!!.groupValues[1].toInt()
        return name to n
    }

    /** Entry of the selected film in the bar: variants (e.g. B/W warm 400) are under their family. */
    private fun carouselId(c: ViewfinderController): String? =
        c.selectedFilm?.let { c.filmLibrary.carouselFilmFor(it)?.id }

    /** Film [offset] places after the selected one; at the end of the list in the other direction (never the selected one itself). */
    private fun filmAt(c: ViewfinderController, offset: Int): String {
        val films = c.filmLibrary.carouselFilms
        val i = films.indexOfFirst { it.id == carouselId(c) }
        val j = if (i + offset in films.indices) i + offset else i - offset
        return films[j.coerceIn(0, films.lastIndex)].id
    }

    /** Farthest film (at most [max] places away) that is fully visible in the bar (tappable). */
    private fun visibleFilmAt(c: ViewfinderController, max: Int): String {
        val bar = compose.onNodeWithTag("preset_carousel").fetchSemanticsNode().boundsInRoot
        for (offset in max downTo 1) for (signed in listOf(offset, -offset)) {
            val id = filmAt(c, signed)
            if (id == carouselId(c)) continue
            val nodes = compose.onAllNodes(hasText(c.filmLibrary.film(id).name) and hasClickAction()).fetchSemanticsNodes()
            if (nodes.any { inBar(it, bar) }) return id
        }
        return filmAt(c, 1)
    }

    /**
     * Entry is placed and lies fully in the bar. The bar creates entries outside the screen in advance without
     * placing them; their bounds are an empty rectangle at 0 and would otherwise seem to lie in the bar.
     */
    private fun inBar(node: androidx.compose.ui.semantics.SemanticsNode, bar: androidx.compose.ui.geometry.Rect): Boolean {
        val b = node.boundsInRoot
        return node.layoutInfo.isPlaced && b.width > 0f && b.left >= bar.left && b.right <= bar.right
    }

    /** Taps the entry [film] that is fully visible in the bar (not one with the same name outside). */
    private fun tapVisible(c: ViewfinderController, film: String) {
        val bar = compose.onNodeWithTag("preset_carousel").fetchSemanticsNode().boundsInRoot
        val all = compose.onAllNodes(hasText(c.filmLibrary.film(film).name) and hasClickAction())
        val index = all.fetchSemanticsNodes().indexOfFirst { inBar(it, bar) }
        assertTrue("$film is not fully visible in the bar", index >= 0)
        all[index].performClick()
    }

    @Test
    fun tapJumpsWithoutIntermediateLooks() {
        val c = started()
        compose.waitForIdle()
        val target = visibleFilmAt(c, 2)
        compose.waitForIdle()
        val before = c.stats().filmChanges
        tapVisible(c, target)
        runCatching { compose.waitUntil(20_000) { c.selectedFilm == target } }
            .onFailure {
                val now = ViewfinderDiagnostics.active
                throw AssertionError("Target $target, selected ${c.selectedFilm}, bar ${centerPosition()}, controller " +
                    "${System.identityHashCode(c)}, active ${now?.let(System::identityHashCode)} (${now?.selectedFilm})", it)
            }
        compose.waitForIdle()
        Thread.sleep(500)
        assertEquals("Intermediate states baked", 1L, c.stats().filmChanges - before)
        assertEquals(c.filmLibrary.film(target).name, centerPosition().first)
        // Neighbors are then ready, prebaked
        val neighbor = c.plainLook(filmAt(c, 1))
        if (!hot()) compose.waitUntil(20_000) { c.isPrebaked(neighbor) }
    }

    /** Effects stay in the bar (docs/51 §3.1), and the neighbor is prebaked with their filter, ageing and block. */
    @Test
    fun neighborsArePrebakedWithTheEffects() {
        val c = started()
        compose.onNodeWithContentDescription(compose.activity.getString(app.nlg.feature.viewfinder.R.string.viewfinder_open_factory)).performClick()
        compose.openLookSections()
        for (id in listOf("front_filter", "expired_film", "light_leak", "dust")) compose.toggleEffect(id)
        compose.waitUntil(20_000) { c.selectedLook?.let { it.filters.size == 1 && it.aging != null && it.adjustments.modules.size == 1 } == true }
        compose.onNodeWithTag("factory_save").performClick()
        compose.onNodeWithTag("factory_try_only").performClick()
        compose.waitForIdle()
        val look = c.selectedLook!!
        fun expected(film: String) = c.plainLook(film).look.copy(filters = look.filters, aging = look.aging, adjustments = look.adjustments)
        val first = visibleFilmAt(c, 1)
        tapVisible(c, first)
        compose.waitUntil(20_000) { c.selectedFilm == first }
        assertEquals(expected(first), c.selectedLook)
        if (hot()) return
        val next = filmAt(c, 1)
        compose.waitUntil(30_000) { c.isPrebaked(c.plainLook(next).copy(look = expected(next))) }
        val hits = c.stats().prebakeHits
        tapVisible(c, next)
        compose.waitUntil(20_000) { c.selectedFilm == next }
        assertEquals("the look that was prebaked", expected(next), c.selectedLook)
        assertTrue("no hit in the cache", c.stats().prebakeHits > hits)
        assertEquals(0.4f, c.effectiveSettings()!!["dust.amount"]!!, 1e-4f)
    }

    /** Accessibility (TalkBack): position is announced, "next/previous preset" selects the neighbor and brings it to the center. */
    @Test
    fun accessibilityActionsStepThroughThePresets() {
        val c = started()
        compose.waitForIdle()
        val res = InstrumentationRegistry.getInstrumentation().targetContext.resources
        val next = res.getString(app.nlg.feature.viewfinder.R.string.carousel_next)
        val previous = res.getString(app.nlg.feature.viewfinder.R.string.carousel_previous)
        val node = compose.onNodeWithTag("preset_carousel")
        val actions = node.fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        // afterwards, depending on the film, the ISO actions (docs/17 §6)
        assertEquals(listOf(next, previous), actions.map { it.label }.take(2))
        // At the end of the films go backwards, otherwise forwards
        val (_, from) = centerPosition()
        val films = c.filmLibrary.carouselFilms
        val forward = films.indexOfFirst { it.id == carouselId(c) } < films.lastIndex
        val (first, second) = if (forward) next to previous else previous to next
        fun perform(label: String) {
            val action = node.fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == label }
            compose.runOnUiThread { action.action() }
        }
        val start = c.selectedFilm
        perform(first)
        compose.waitUntil(20_000) { c.selectedFilm != start }
        compose.waitUntil(5_000) { centerPosition().second == from + if (forward) 1 else -1 }
        assertEquals("Center does not follow the selection", c.filmLibrary.film(c.selectedFilm!!).name, centerPosition().first)
        perform(second)
        compose.waitUntil(20_000) { c.selectedFilm == start }
        compose.waitUntil(5_000) { centerPosition().second == from }
    }

    @Test
    fun swipeFollowsTheCenterAndUsesPrebakedNeighbors() {
        val c = started()
        compose.waitForIdle()
        val (_, from) = centerPosition()
        val changes = c.stats().filmChanges
        val hits = c.stats().prebakeHits
        // drag slowly, in the direction with more films (to the left: later films come to the center). At the end of the
        // bar there is "+ Neu" (+ new), which selects no film; the drag must not end there.
        val films = c.filmLibrary.carouselFilms
        val i = films.indexOfFirst { it.id == carouselId(c) }
        val toLater = i < films.size / 2
        compose.onNodeWithTag("preset_carousel").performTouchInput {
            if (toLater) swipeLeft(right * 0.85f, left + width * 0.15f, 1_500)
            else swipeRight(left + width * 0.15f, right * 0.85f, 1_500)
        }
        compose.waitForIdle()
        compose.waitUntil(20_000) { c.selectedFilm != null && centerPosition().first == c.filmLibrary.film(c.selectedFilm!!).name }
        Thread.sleep(500)
        val (name, to) = centerPosition()
        val passed = abs(to - from)
        assertTrue("not moved", passed > 0)
        assertEquals(name, c.filmLibrary.film(c.selectedFilm!!).name)
        val made = c.stats().filmChanges - changes
        assertTrue("$made changes for $passed entries", made in 1..(passed + 1).toLong())
        // One step further: the neighbor was prebaked after snapping, the change needs no baking
        val next = c.plainLook(filmAt(c, 1))
        if (hot()) return  // strong heating: no prebaking (docs/17 §4.3), the rest does not apply
        compose.waitUntil(20_000) { c.isPrebaked(next) }
        val hitsBefore = c.stats().prebakeHits
        tapVisible(c, next.film)
        compose.waitUntil(20_000) { c.selectedFilm == next.film }
        assertTrue("no hit in the cache", c.stats().prebakeHits > hitsBefore)
        assertTrue(c.stats().prebakeHits >= hits)
        // Make sure the default film can be selected again for other tests
        assertTrue(c.filmLibrary.carouselFilms.any { it.id == c.filmLibrary.defaultFilm })
    }

    /**
     * ISO gesture (docs/17 §6): pressing on the pill and dragging down selects the higher sensitivity of the same
     * family; the bar stays on its entry. If a film without a family is in the center, first go to the next one with one.
     */
    @Test
    fun verticalDragOnThePillChangesTheSpeed() {
        val c = started()
        compose.waitForIdle()
        val films = c.filmLibrary.films
        val res = InstrumentationRegistry.getInstrumentation().targetContext.resources
        val next = res.getString(app.nlg.feature.viewfinder.R.string.carousel_next)
        val node = compose.onNodeWithTag("preset_carousel")
        repeat(8) {
            val id = c.selectedFilm ?: return@repeat
            if (app.nlg.core.presets.FilmFamilies.speedLadder(id, films).size > 1) return@repeat
            val before = id
            val action = node.fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == next }
            compose.runOnUiThread { action.action() }
            compose.waitUntil(20_000) { c.selectedFilm != before }
        }
        val start = c.selectedFilm!!
        val ladder = app.nlg.core.presets.FilmFamilies.speedLadder(start, films)
        assertTrue("no film with a family found", ladder.size > 1)
        // Direction with room: toward the higher stage, unless the selection is already the highest
        val up = ladder.last().id != start
        val expected = app.nlg.core.presets.FilmFamilies.speedStep(start, if (up) 1 else -1, films)!!.id
        val (_, position) = centerPosition()
        val density = compose.activity.resources.displayMetrics.density
        node.performTouchInput {
            down(center)
            val dy = (if (up) 1f else -1f) * 40f * density  // down is higher; one stage (28 dp), not two
            for (k in 1..8) moveTo(center + androidx.compose.ui.geometry.Offset(0f, dy * k / 8f))
            up()
        }
        compose.waitUntil(20_000) { c.selectedFilm == expected }
        compose.waitForIdle()
        assertEquals("Bar has moved", position, centerPosition().second)
        assertEquals(c.filmLibrary.film(expected).name, centerPosition().first)
    }
}
