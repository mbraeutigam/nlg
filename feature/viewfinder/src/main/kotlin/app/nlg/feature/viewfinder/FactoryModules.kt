package app.nlg.feature.viewfinder

import androidx.compose.runtime.Composable
import app.nlg.core.lookui.ModuleControls

/** Tab "Bausteine" (blocks) of the Presets Factory: the same controls as in the development space. */
@Composable
internal fun ModulesSection(c: ViewfinderController, f: FilmState, state: FactoryState) {
    val s = f.settings ?: return
    ModuleControls(s, c.filmDefaults ?: s, factoryEdit(f, state))
}
