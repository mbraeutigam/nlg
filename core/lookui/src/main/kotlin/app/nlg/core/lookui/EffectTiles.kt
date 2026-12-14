package app.nlg.core.lookui

import androidx.annotation.StringRes
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.nlg.core.design.NlgShapes
import app.nlg.core.engine.Viewfinder
import app.nlg.core.presets.EffectLabel
import app.nlg.core.presets.EffectStack
import app.nlg.core.presets.EffectStacks
import app.nlg.core.presets.FilmLibrary
import kotlin.random.Random

/**
 * Effects of the look card: the current [look] and the recipe in it ([label]). [onChange] gets look and controls after a
 * change of a single effect, [onPick] the tapped recipe (null = switch off). With [onShown] the card scrolls to the section once
 * and then calls [onShown]. [series]: further frames exist or can be taken (always true in the viewfinder). [onSaved] gets
 * the label of the own recipe that the current effects were saved as; null = the card cannot save.
 */
class EffectPick(val look: Look, val label: EffectLabel?, val series: Boolean = true,
                 val onChange: (Look, Viewfinder.FilmSettings) -> Unit, val onPick: (EffectStack?) -> Unit,
                 val onShown: (() -> Unit)? = null, val onSaved: ((EffectLabel) -> Unit)? = null)

@StringRes
private fun recipeNameRes(id: String): Int? = when (id) {
    "toy_camera" -> R.string.effect_recipe_toy_camera
    "day_for_night" -> R.string.effect_recipe_day_for_night
    "newsprint" -> R.string.effect_recipe_newsprint
    "rainy_slides" -> R.string.effect_recipe_rainy_slides
    "stand_development" -> R.string.effect_recipe_stand_development
    "home_movie" -> R.string.effect_recipe_home_movie
    "magic_lantern" -> R.string.effect_recipe_magic_lantern
    "wet_plate" -> R.string.effect_recipe_wet_plate
    "flea_market" -> R.string.effect_recipe_flea_market
    "school_paper" -> R.string.effect_recipe_school_paper
    "attic_film" -> R.string.effect_recipe_attic_film
    "daydream" -> R.string.effect_recipe_daydream
    "art_portfolio" -> R.string.effect_recipe_art_portfolio
    "photo_booth" -> R.string.effect_recipe_photo_booth
    else -> null
}

/**
 * Name of the recipe [id]: a starter in the app's language, an own one as it is called now, otherwise [fallback] (the name in
 * the look or file), for example after the recipe was deleted.
 */
@Composable
fun effectName(library: FilmLibrary, id: String, fallback: String): String =
    recipeNameRes(id)?.let { stringResource(it) } ?: library.ownEffects.get(id)?.name ?: fallback

/** Names of the starter recipes in the app's language; own recipes must not take them. */
@Composable
fun starterNames(): List<String> = EffectStack.STARTERS.mapNotNull { id -> recipeNameRes(id)?.let { stringResource(it) } }

/** Names of the effects in the recipe [stack], separated by commas; empty if it only has borrowed or unknown values. */
@Composable
fun effectSummary(stack: EffectStack): String = effectsIn(stack).map { effectTitle(it) }.joinToString()

/**
 * Row of the recipes [stacks] as tiles with the line "Aktiv · <name> · geändert" (active · name · changed) above it
 * (docs/51 §4.1). A tap on the active tile or on "Ohne" (none) switches the recipe off. [onPicked] runs before every pick or
 * switch-off. Test tags `effect_recipe_<id>` and `effect_recipe_state`.
 */
@Composable
internal fun EffectTiles(library: FilmLibrary, stacks: List<EffectStack>, pick: EffectPick, s: Viewfinder.FilmSettings,
                         d: Viewfinder.FilmSettings, mono: Boolean, onPicked: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val label = shownEffects(pick.look, s, d, pick.label)
    val active = label?.let { l -> stacks.firstOrNull { it.id == l.id } }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(stringResource(R.string.effect_recipes), style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant,
            modifier = Modifier.semantics { heading() })
        Text(when {
            label == null -> stringResource(R.string.effect_recipe_inactive)
            active != null && effectsDiffer(pick.look, s, d, active, mono) ->
                stringResource(R.string.effect_recipe_changed, effectName(library, label.id, label.name))
            else -> stringResource(R.string.effect_recipe_active, effectName(library, label.id, label.name))
        }, style = MaterialTheme.typography.bodyMedium, color = if (label != null) cs.primary else cs.onSurfaceVariant,
            modifier = Modifier.testTag("effect_recipe_state"))
        val chosen = stacks.indexOfFirst { it.id == label?.id } + 1  // 0 = "Ohne" (none)
        val list = rememberLazyListState()
        // Scrolls to the active recipe when the card opens and after a change; the tile before it stays visible
        LaunchedEffect(chosen) { list.animateScrollToItem((chosen - 1).coerceAtLeast(0)) }
        LazyRow(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("effect_recipe_row"), state = list,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(stacks.size + 1) { i ->
                val stack = stacks.getOrNull(i - 1)
                val selected = if (stack == null) label == null else stack.id == label?.id
                EffectTile(stack?.id, stack?.let { effectName(library, it.id, it.name) } ?: stringResource(R.string.effect_recipe_none), selected) {
                    if (stack != null || label != null) {
                        onPicked()
                        pick.onPick(stack.takeIf { !selected })
                    }
                }
            }
        }
    }
}

@Composable
private fun EffectTile(id: String?, name: String, selected: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val scale by animateFloatAsState(if (selected) 1.04f else 1f,
        spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow), label = "recipe")
    // Six times the size of the label, so every name fits into two lines; a longer word makes the tile wider. Not a large
    // sp value: the font scale of the system enlarges large sizes less than the text of the label.
    val minWidth = (with(LocalDensity.current) { MaterialTheme.typography.labelMedium.fontSize.toDp() } * 6).coerceAtLeast(92.dp)
    Column(Modifier.width(IntrinsicSize.Min).widthIn(min = minWidth).scale(scale).clip(NlgShapes.L).clickable(onClick = onClick)
        .semantics { this.selected = selected; role = Role.RadioButton }.testTag("effect_recipe_${id ?: "none"}")
        .padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(84.dp, 64.dp).clip(NlgShapes.M)
            .border(if (selected) 3.dp else 0.dp, if (selected) cs.primary else Color.Transparent, NlgShapes.M)) {
            if (id != null && EffectStacks.isOwn(id)) OwnRecipeImage(Modifier.fillMaxSize()) else Canvas(Modifier.fillMaxSize()) { drawRecipe(id) }
        }
        Spacer(Modifier.height(6.dp))
        // Always two lines: the row keeps its height while scrolling
        Text(name, style = MaterialTheme.typography.labelMedium, minLines = 2, maxLines = 2, textAlign = TextAlign.Center,
            color = if (selected) cs.primary else cs.onSurface, fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal)
    }
}

/** Image of every own recipe: three sliders in the colors of the system, unlike the little scenes of the starters. */
@Composable
fun OwnRecipeImage(modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Canvas(modifier.background(cs.primaryContainer)) {
        val w = size.minDimension * 0.07f
        for ((i, x) in listOf(0.62f, 0.34f, 0.74f).withIndex()) {
            val y = size.height * (0.26f + 0.24f * i)
            drawLine(cs.onPrimaryContainer, Offset(size.width * 0.2f, y), Offset(size.width * 0.8f, y), w, StrokeCap.Round)
            drawCircle(cs.primaryContainer, w * 2.2f, Offset(size.width * x, y))
            drawCircle(cs.onPrimaryContainer, w * 1.5f, Offset(size.width * x, y))
        }
    }
}

// --- Images of the tiles -------------------------------------------------------------------------------------------

/** Fixed colors of the little images: they show image content and stay the same in dark mode. */
private object Scene {
    val DAY = listOf(Color(0xFF7EC8F2), Color(0xFFE6F4FB), Color(0xFFFFE07A), Color(0xFF5FA36A))
    val NIGHT = listOf(Color(0xFF14264A), Color(0xFF3D5C8C), Color(0xFFE8F0FF), Color(0xFF14202E))
    val FADED = listOf(Color(0xFFD9B79A), Color(0xFFF0DEC2), Color(0xFFFFF3D6), Color(0xFFA3805F))
    val STALE = listOf(Color(0xFF8FA396), Color(0xFFC9C7A6), Color(0xFFF0E6B8), Color(0xFF6D7C58))
    val SOFT = listOf(Color(0xFFCFE3F2), Color(0xFFF7F0F4), Color(0xFFFFF6DC), Color(0xFFA9C9B0))
    val GRAY = listOf(Color(0xFF9E9A93), Color(0xFFD9D6D0), Color(0xFFF4F1EA), Color(0xFF4A4743))
    val PLATE = listOf(Color(0xFFC9B79C), Color(0xFFE5D6BC), Color(0xFFF2E7D2), Color(0xFF3B2E22))
    val INK = Color(0xFF1E1C1A)
    val PAPER = Color(0xFFF1ECDF)
    val LEAK = Color(0xFFFF6A2B)
    val WARM = Color(0xFFFFC56B)
}

/** Landscape with sky (top, bottom), sun and hill from [c], inside [at] … [at] + [area]. */
private fun DrawScope.drawScene(c: List<Color>, at: Offset = Offset.Zero, area: Size = size) {
    drawRect(Brush.verticalGradient(c.subList(0, 2), at.y, at.y + area.height), at, area)
    drawCircle(c[2], area.minDimension * 0.15f, at + Offset(area.width * 0.7f, area.height * 0.32f))
    drawArc(c[3], 180f, 180f, true, at + Offset(0f, area.height * 0.55f), Size(area.width, area.height * 0.9f))
}

private fun DrawScope.drawVignette(alpha: Float) =
    drawRect(Brush.radialGradient(0.45f to Color.Transparent, 1f to Color.Black.copy(alpha = alpha), radius = size.width * 0.62f))

/** Vertical scratches and dust. */
private fun DrawScope.drawWear(lines: Int, specks: Int) {
    val rnd = Random(3)
    repeat(lines) {
        val x = rnd.nextFloat() * size.width
        drawLine(Color.White.copy(alpha = 0.6f), Offset(x, 0f), Offset(x + 4f, size.height), 2f)
    }
    repeat(specks) { drawCircle(Scene.INK.copy(alpha = 0.5f), 2f, Offset(rnd.nextFloat() * size.width, rnd.nextFloat() * size.height)) }
}

/** Image of the recipe [id]; null = without a recipe. Unknown recipes show the plain landscape. */
private fun DrawScope.drawRecipe(id: String?) {
    val w = size.width
    val h = size.height
    when (id) {
        "toy_camera" -> {
            drawScene(Scene.DAY)
            drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Scene.LEAK.copy(alpha = 0.85f)), w * 0.6f, w))
            drawVignette(0.75f)
        }
        "day_for_night" -> { drawScene(Scene.NIGHT); drawVignette(0.4f) }
        "newsprint" -> {
            drawRect(Scene.PAPER)
            val n = 12
            for (i in 0..n) for (k in 0..(n * h / w).toInt() + 1)
                drawCircle(Scene.INK, w / n * (0.1f + 0.42f * k * w / (n * h)), Offset(w / n * (i + if (k % 2 == 0) 0f else 0.5f), w / n * k))
        }
        "rainy_slides" -> { drawScene(Scene.FADED); drawWear(4, 14); drawVignette(0.6f) }
        "stand_development" -> {
            drawScene(Scene.GRAY)
            // Bright line along the edge of the hill: the adjacency effect
            drawArc(Color.White, 180f, 180f, false, Offset(0f, h * 0.55f - 4f), Size(w, h * 0.9f), style = Stroke(5f))
        }
        "home_movie" -> {
            drawScene(Scene.FADED)
            drawWear(3, 8)
            drawRect(Scene.INK, size = Size(w * 0.17f, h))
            for (k in 0 until 3) drawRoundRect(Scene.PAPER, Offset(w * 0.04f, h * (0.1f + 0.31f * k)), Size(w * 0.09f, h * 0.17f), CornerRadius(5f))
        }
        "magic_lantern" -> {
            drawRect(Scene.INK)
            drawScene(Scene.FADED, Offset(w * 0.2f, h * 0.15f), Size(w * 0.6f, h * 0.7f))
            drawRect(Scene.WARM.copy(alpha = 0.25f), Offset(w * 0.2f, h * 0.15f), Size(w * 0.6f, h * 0.7f))
        }
        "wet_plate" -> {
            drawScene(Scene.PLATE)
            drawVignette(0.8f)
            drawArc(Scene.INK, 0f, 90f, true, Offset(w * 0.55f, h * 0.45f), Size(w * 0.5f, h * 0.6f))
        }
        "flea_market" -> {
            drawRect(Scene.PAPER)
            drawScene(Scene.FADED, Offset(w * 0.14f, h * 0.08f), Size(w * 0.72f, h * 0.66f))
        }
        "school_paper" -> {
            drawRect(Color.White)
            drawCircle(Scene.INK, h * 0.14f, Offset(w * 0.7f, h * 0.32f), style = Stroke(4f))
            drawArc(Scene.INK, 180f, 180f, true, Offset(0f, h * 0.55f), Size(w, h * 0.9f))
            for (x in listOf(0.22f, 0.3f, 0.83f)) drawLine(Scene.INK.copy(alpha = 0.35f), Offset(w * x, 0f), Offset(w * x, h), 3f)
        }
        "attic_film" -> { drawScene(Scene.STALE); drawWear(0, 40) }
        "daydream" -> {
            drawScene(Scene.SOFT)
            drawCircle(Brush.radialGradient(listOf(Color.White, Color.Transparent), Offset(w * 0.7f, h * 0.32f), h * 0.6f),
                h * 0.6f, Offset(w * 0.7f, h * 0.32f))
        }
        "art_portfolio" -> {
            drawRect(Scene.PAPER)
            drawRect(Scene.GRAY[0].copy(alpha = 0.5f), Offset(w * 0.14f, h * 0.12f), Size(w * 0.72f, h * 0.76f), style = Stroke(3f))
            drawScene(Scene.PLATE, Offset(w * 0.22f, h * 0.22f), Size(w * 0.56f, h * 0.56f))
        }
        "photo_booth" -> {
            drawRect(Scene.PAPER)
            for (k in 0 until 4) drawScene(Scene.GRAY, Offset(w * (0.04f + 0.24f * k), h * 0.2f), Size(w * 0.2f, h * 0.6f))
        }
        else -> drawScene(Scene.DAY)
    }
}
