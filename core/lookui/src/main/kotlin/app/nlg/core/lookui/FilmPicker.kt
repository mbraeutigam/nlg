package app.nlg.core.lookui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.nlg.core.presets.FilmLibrary
import kotlin.math.roundToInt

/**
 * Film picker for factory, darkroom and roll (docs/28 §3.2), same as the preset bar:
 * - on top one choice per film family, sorted by color (`FilmLibrary.carouselFilms`);
 * - below, if there is more than one, the films of the selected family: speeds ("Warm 200 · 400 · 800")
 *   and variants ("Kino Nacht 400 Glühen").
 *
 * Tapping a family selects its representative, unless the selected film already belongs to it. [include] hides films
 * (e.g. without variants). Test tags: family `<tagPrefix>family_<representative>`, film `<tagPrefix><id>`.
 */
@Composable
fun FilmPicker(
    library: FilmLibrary,
    selected: String?,
    onSelect: (String) -> Unit,
    tagPrefix: String = "film_",
    include: (FilmLibrary.Film) -> Boolean = { true },
) {
    val families = library.carouselFilms.filter(include)
    val current = selected?.let { library.carouselFilmFor(it) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // Selected family and selected film visible, even if they are further to the right on opening
        val familyRow = rememberSelectedInView(current?.id)
        Row(Modifier.horizontalScroll(familyRow.scroll), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (rep in families) {
                val on = current?.id == rep.id
                FilterChip(selected = on, label = { Text(rep.family, maxLines = 1) },
                    modifier = Modifier.testTag("${tagPrefix}family_${rep.id}").then(familyRow.track(on)),
                    onClick = { if (!on) onSelect(rep.id) })
            }
        }
        val members = current?.let { membersOf(library, it.id) }.orEmpty().filter(include)
        if (members.size > 1) {
            val memberRow = rememberSelectedInView(selected)
            Row(Modifier.horizontalScroll(memberRow.scroll), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (m in members) {
                    val on = m.id == selected
                    FilterChip(selected = on, label = { Text(m.name, maxLines = 1) },
                        modifier = Modifier.testTag("$tagPrefix${m.id}").then(memberRow.track(on)),
                        onClick = { if (!on) onSelect(m.id) })
                }
            }
        }
    }
}

/** Sideways scrollable row that brings its selected entry into the visible area. */
private class SelectedInView(val scroll: ScrollState) {
    /** Position of the selected entry in the row (left, right) in px; null = not measured yet. */
    var bounds by mutableStateOf<Pair<Int, Int>?>(null)

    /** For the selected entry: remember the position. */
    fun track(selected: Boolean): Modifier = if (!selected) Modifier else Modifier.onPlaced { c ->
        val x = c.positionInParent().x.roundToInt()
        bounds = x to x + c.size.width
    }
}

/**
 * Row with scroll state; if the selected entry ([key]) is wholly or partly outside, it scrolls so that it is
 * visible with some distance to the left edge (the entry before it still peeks out).
 */
@Composable
private fun rememberSelectedInView(key: String?): SelectedInView {
    val row = remember { SelectedInView(ScrollState(0)) }
    val margin = with(LocalDensity.current) { 32.dp.roundToPx() }
    val bounds = row.bounds
    LaunchedEffect(key, bounds) {
        val (left, right) = bounds ?: return@LaunchedEffect
        val s = row.scroll
        val view = s.viewportSize
        if (view <= 0 || (left >= s.value && right <= s.value + view)) return@LaunchedEffect
        s.animateScrollTo((left - margin).coerceIn(0, s.maxValue))
    }
    return row
}

/** Films of the family of [id] by speed, then variants of the base films ("cinemanight400-halo"). */
internal fun membersOf(library: FilmLibrary, id: String): List<FilmLibrary.Film> {
    val base = library.variantBase(id)?.id ?: id
    val family = library.familyOf(base)
    val variants = library.films.filter { f -> family.any { library.variantBase(f.id)?.id == it.id } }
    return family + variants
}
