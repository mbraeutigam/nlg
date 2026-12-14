package app.nlg.core.lookui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.nlg.core.lookui.gen.ModuleStrings
import java.text.Normalizer

/** Name of the effect: its own or that of the module. */
@StringRes
internal fun titleRes(e: SpecialEffect): Int? = e.title ?: ModuleStrings.title(e.id)

/** Name of the effect in the app's language. */
@Composable
fun effectTitle(e: SpecialEffect): String = titleRes(e)?.let { stringResource(it) } ?: e.id

/**
 * Whether the [texts] of an effect (name, short text) match the search [query]: every word of the query occurs in one of them.
 * Case does not matter, and an umlaut matches each of its spellings (ä = ae = a).
 */
internal fun matchesSearch(query: String, texts: List<String>): Boolean =
    query.split(' ', ',').filter { it.isNotBlank() }.all { w -> FOLDS.any { fold -> texts.any { fold(w) in fold(it) } } }

private val UMLAUTS = mapOf('ä' to "ae", 'ö' to "oe", 'ü' to "ue")

/** Lower case without accents: ä → a, ß → ss. */
private fun plain(s: String): String = Normalizer.normalize(s.lowercase().replace("ß", "ss"), Normalizer.Form.NFD)
    .filter { it.category != CharCategory.NON_SPACING_MARK }

/** Like [plain], but umlauts spelled out: ä → ae. */
private fun spelled(s: String): String = plain(Normalizer.normalize(s.lowercase(), Normalizer.Form.NFC).map { UMLAUTS[it] ?: it.toString() }.joinToString(""))

private val FOLDS = listOf(::plain, ::spelled)
