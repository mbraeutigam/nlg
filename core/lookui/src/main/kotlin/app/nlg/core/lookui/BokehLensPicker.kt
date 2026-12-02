package app.nlg.core.lookui

import app.nlg.core.design.NlgShapes
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nlg.core.engine.NlgEngine
import app.nlg.core.media.BokehGroup
import app.nlg.core.media.BokehLens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt

// Lens picker for the bokeh (docs/42 §6.5): groups with small core images, shared by darkroom and viewfinder.

private val LENS_NAMES = mapOf(
    "klar" to R.string.darkroom_bokeh_clear, "seifenblase" to R.string.darkroom_bokeh_soap, "weich" to R.string.darkroom_bokeh_soft,
    "penta" to R.string.darkroom_bokeh_penta, "sonor" to R.string.darkroom_bokeh_sonor, "satin" to R.string.darkroom_bokeh_satin,
    "velum" to R.string.darkroom_bokeh_velum, "monokel" to R.string.darkroom_bokeh_monokel,
    "anulus" to R.string.darkroom_bokeh_anulus, "ovalis" to R.string.darkroom_bokeh_ovalis,
    "stella" to R.string.darkroom_bokeh_stella, "asphera" to R.string.darkroom_bokeh_asphera,
    "bifo" to R.string.darkroom_bokeh_bifo, "gemini" to R.string.darkroom_bokeh_gemini,
    "rima" to R.string.darkroom_bokeh_rima, "luna" to R.string.darkroom_bokeh_luna, "chroma" to R.string.darkroom_bokeh_chroma,
    "reticula" to R.string.darkroom_bokeh_reticula,
    // Wave 4 (docs/43)
    "favus" to R.string.darkroom_bokeh_favus, "septima" to R.string.darkroom_bokeh_septima,
    "trigon" to R.string.darkroom_bokeh_trigon, "rhombus" to R.string.darkroom_bokeh_rhombus,
    "serra" to R.string.darkroom_bokeh_serra, "purpura" to R.string.darkroom_bokeh_purpura,
    "vesper" to R.string.darkroom_bokeh_vesper, "mobilis" to R.string.darkroom_bokeh_mobilis,
    "tinctura" to R.string.darkroom_bokeh_tinctura, "nimbus" to R.string.darkroom_bokeh_nimbus,
    "bulla" to R.string.darkroom_bokeh_bulla, "duplex" to R.string.darkroom_bokeh_duplex,
    "orbis" to R.string.darkroom_bokeh_orbis, "aranea" to R.string.darkroom_bokeh_aranea,
    "oblonga" to R.string.darkroom_bokeh_oblonga, "zonula" to R.string.darkroom_bokeh_zonula,
    "devia" to R.string.darkroom_bokeh_devia, "tricorn" to R.string.darkroom_bokeh_tricorn,
    "fascia" to R.string.darkroom_bokeh_fascia, "trichroma" to R.string.darkroom_bokeh_trichroma,
    "iris" to R.string.darkroom_bokeh_iris, "helix" to R.string.darkroom_bokeh_helix,
    "turbina" to R.string.darkroom_bokeh_turbina, "tessella" to R.string.darkroom_bokeh_tessella,
    "cyclos" to R.string.darkroom_bokeh_cyclos, "crux" to R.string.darkroom_bokeh_crux,
    "flora" to R.string.darkroom_bokeh_flora, "tigris" to R.string.darkroom_bokeh_tigris,
    "fractus" to R.string.darkroom_bokeh_fractus,
    "ocellus" to R.string.darkroom_bokeh_ocellus, "rotula" to R.string.darkroom_bokeh_rotula,
)

private val LENS_HINTS = mapOf(
    "klar" to R.string.darkroom_bokeh_clear_hint, "seifenblase" to R.string.darkroom_bokeh_soap_hint,
    "weich" to R.string.darkroom_bokeh_soft_hint, "penta" to R.string.darkroom_bokeh_penta_hint,
    "sonor" to R.string.darkroom_bokeh_sonor_hint, "satin" to R.string.darkroom_bokeh_satin_hint,
    "velum" to R.string.darkroom_bokeh_velum_hint, "monokel" to R.string.darkroom_bokeh_monokel_hint,
    "anulus" to R.string.darkroom_bokeh_anulus_hint, "ovalis" to R.string.darkroom_bokeh_ovalis_hint,
    "stella" to R.string.darkroom_bokeh_stella_hint, "asphera" to R.string.darkroom_bokeh_asphera_hint,
    "bifo" to R.string.darkroom_bokeh_bifo_hint,
    "gemini" to R.string.darkroom_bokeh_gemini_hint, "rima" to R.string.darkroom_bokeh_rima_hint,
    "luna" to R.string.darkroom_bokeh_luna_hint, "chroma" to R.string.darkroom_bokeh_chroma_hint,
    "reticula" to R.string.darkroom_bokeh_reticula_hint,
    // Wave 4 (docs/43)
    "favus" to R.string.darkroom_bokeh_favus_hint, "septima" to R.string.darkroom_bokeh_septima_hint,
    "trigon" to R.string.darkroom_bokeh_trigon_hint, "rhombus" to R.string.darkroom_bokeh_rhombus_hint,
    "serra" to R.string.darkroom_bokeh_serra_hint, "purpura" to R.string.darkroom_bokeh_purpura_hint,
    "vesper" to R.string.darkroom_bokeh_vesper_hint, "mobilis" to R.string.darkroom_bokeh_mobilis_hint,
    "tinctura" to R.string.darkroom_bokeh_tinctura_hint, "nimbus" to R.string.darkroom_bokeh_nimbus_hint,
    "bulla" to R.string.darkroom_bokeh_bulla_hint, "duplex" to R.string.darkroom_bokeh_duplex_hint,
    "orbis" to R.string.darkroom_bokeh_orbis_hint, "aranea" to R.string.darkroom_bokeh_aranea_hint,
    "oblonga" to R.string.darkroom_bokeh_oblonga_hint, "zonula" to R.string.darkroom_bokeh_zonula_hint,
    "devia" to R.string.darkroom_bokeh_devia_hint, "tricorn" to R.string.darkroom_bokeh_tricorn_hint,
    "fascia" to R.string.darkroom_bokeh_fascia_hint, "trichroma" to R.string.darkroom_bokeh_trichroma_hint,
    "iris" to R.string.darkroom_bokeh_iris_hint, "helix" to R.string.darkroom_bokeh_helix_hint,
    "turbina" to R.string.darkroom_bokeh_turbina_hint, "tessella" to R.string.darkroom_bokeh_tessella_hint,
    "cyclos" to R.string.darkroom_bokeh_cyclos_hint, "crux" to R.string.darkroom_bokeh_crux_hint,
    "flora" to R.string.darkroom_bokeh_flora_hint, "tigris" to R.string.darkroom_bokeh_tigris_hint,
    "fractus" to R.string.darkroom_bokeh_fractus_hint,
    "ocellus" to R.string.darkroom_bokeh_ocellus_hint, "rotula" to R.string.darkroom_bokeh_rotula_hint,
)

/** Display name of a lens; without a text of its own the identifier. */
@Composable
fun bokehLensLabel(lens: BokehLens): String = LENS_NAMES[lens.id]?.let { stringResource(it) } ?: lens.id

/** A sentence on what the blur of the lens looks like; null for lenses without a text. */
@Composable
fun bokehLensHint(lens: BokehLens): String? = LENS_HINTS[lens.id]?.let { stringResource(it) }

@Composable
private fun bokehGroupLabel(group: BokehGroup): String = stringResource(when (group) {
    BokehGroup.CLASSIC -> R.string.darkroom_bokeh_group_classic
    BokehGroup.SOFT -> R.string.darkroom_bokeh_group_soft
    BokehGroup.SHAPE -> R.string.darkroom_bokeh_group_shape
    BokehGroup.FOCUS -> R.string.darkroom_bokeh_group_focus
    BokehGroup.CREATIVE -> R.string.darkroom_bokeh_group_creative
})

/** Blur circle of the core image in pixels: large enough that sieve, grid and onion rings can be recognized. */
private const val KERNEL_RADIUS = 20f

/** Aperture of the core image: stopped down so that blade shapes (pentagon, star) are visible that would be round wide open. */
private const val KERNEL_F_NUMBER = 4.0

// Core images per lens and blade state; they depend only on the values that engineValues provides
private val kernelCache = ConcurrentHashMap<String, ImageBitmap>()

/**
 * Core image of a lens: the disc a bright point behind the focal plane turns into, computed by the
 * engine with the same values as the photo. null if the engine is missing (preview in the editor, tests on the desktop).
 */
private fun kernelBitmap(lens: BokehLens): ImageBitmap? {
    val json = lens.engineValues(KERNEL_F_NUMBER).toString()
    kernelCache[json]?.let { return it }
    val (size, rgb) = runCatching { NlgEngine.bokehKernel(json, -KERNEL_RADIUS) }.getOrNull() ?: return null
    val centre = (size - 1) / 2f
    // Square root as a tone curve: the soft falloff (apodization, soft share) stays visible next to bright edges. The
    // soft share extends to the edge of the core square; a round falloff just behind the blur circle fades
    // it out, otherwise a gray square would appear around soft discs.
    fun channel(i: Int, c: Int): Int {
        val d = kotlin.math.hypot(i % size - centre, i / size - centre)
        val fade = ((KERNEL_RADIUS + 1.5f - d) / 1.5f).coerceIn(0f, 1f)
        return (sqrt(rgb[i * 3 + c].coerceIn(0f, 1f)) * fade * 255f + 0.5f).toInt()
    }
    val px = IntArray(size * size) { i -> (0xFF shl 24) or (channel(i, 0) shl 16) or (channel(i, 1) shl 8) or channel(i, 2) }
    return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888).asImageBitmap().also { kernelCache[json] = it }
}

/**
 * Lenses in groups, one tile per lens with core image and name. [selected]: identifier of the selected lens
 * or null. [lenses] restricts the selection. The tiles carry the
 * test tag [tagPrefix] + identifier.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BokehLensPicker(selected: String?, tagPrefix: String, modifier: Modifier = Modifier,
                    lenses: List<BokehLens> = BokehLens.entries, off: BokehOff? = null, onSelect: (BokehLens) -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // "Aus" (off) as the first tile in the same style (viewfinder); the darkroom passes none
        off?.let { BokehOffTile(it.selected, it.label, tagPrefix + "off", it.onClick) }
        for ((group, all) in BokehLens.groups) {
            val list = all.filter { it in lenses }
            if (list.isEmpty()) continue
            Text(bokehGroupLabel(group), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (lens in list) LensTile(lens, lens.id == selected, tagPrefix + lens.id) { onSelect(lens) }
            }
        }
    }
}

/** Tile "Aus" (off) before the lenses: [label] as the name, [selected] if no bokeh is chosen. */
class BokehOff(val label: String, val selected: Boolean, val onClick: () -> Unit)

/** Tile "Aus" (off) in the style of the lens tiles: black field with a crossed-out circle, [label] below. */
@Composable
fun BokehOffTile(selected: Boolean, label: String, tag: String, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.width(76.dp).clip(NlgShapes.M)
        .selectable(selected = selected, role = Role.RadioButton, onClick = onClick).testTag(tag).padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(56.dp).clip(NlgShapes.S).background(Color.Black)
            .then(if (selected) Modifier.border(2.dp, cs.primary, NlgShapes.S) else Modifier),
            contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(28.dp)) {
                val w = 2.dp.toPx()
                drawCircle(Color.Gray, size.minDimension / 2 - w, style = Stroke(w))
                drawLine(Color.Gray, Offset(size.width * 0.2f, size.height * 0.8f), Offset(size.width * 0.8f, size.height * 0.2f), w)
            }
        }
        Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (selected) cs.primary else cs.onSurface, fontWeight = if (selected) FontWeight.Medium else null,
            modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun LensTile(lens: BokehLens, selected: Boolean, tag: String, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val image by produceState<ImageBitmap?>(null, lens.id) { value = withContext(Dispatchers.Default) { kernelBitmap(lens) } }
    Column(Modifier.width(76.dp).clip(NlgShapes.M)
        .selectable(selected = selected, role = Role.RadioButton, onClick = onClick).testTag(tag).padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        // The core image is always on black: this is how a light source looks in the blur
        Box(Modifier.size(56.dp).clip(NlgShapes.S).background(Color.Black)
            .then(if (selected) Modifier.border(2.dp, cs.primary, NlgShapes.S) else Modifier),
            contentAlignment = Alignment.Center) {
            image?.let { Image(it, contentDescription = null, modifier = Modifier.size(44.dp), filterQuality = FilterQuality.Medium) }
        }
        Text(bokehLensLabel(lens), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (selected) cs.primary else cs.onSurface, fontWeight = if (selected) FontWeight.Bold else null,
            modifier = Modifier.padding(top = 4.dp))
    }
}
