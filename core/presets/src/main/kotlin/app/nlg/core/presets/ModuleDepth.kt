package app.nlg.core.presets

import app.nlg.core.presets.gen.ModuleCatalog

/**
 * Modules that read the depth of the scene (module.yaml `reads: [scene.depth]`). The app estimates the depth only while
 * one of them is on, i.e. while its control `depth_when` is ≠ 0 (or the bokeh needs the depth).
 */
object ModuleDepth {
    /** Controls (`<module>.<control>`) that switch the use of the depth on. */
    val CONTROLS: List<String> = ModuleCatalog.MODULES.mapNotNull { it.depthWhen }

    private val defaults: Map<String, Float> = CONTROLS.associateWith { name ->
        (ModuleCatalog.PARAMS.firstOrNull { it.name == name }?.default as? Number)?.toFloat() ?: 0f
    }

    /** True if a module that reads the depth is on; [value] gives the value of a control, null = its default. */
    fun needed(value: (String) -> Float?): Boolean = CONTROLS.any { (value(it) ?: defaults.getValue(it)) != 0f }

    /** The same for settings by name (`<module>.<control>`, e.g. the settings of a recipe). */
    fun needed(settings: Map<String, Float>): Boolean = needed { settings[it] }
}
