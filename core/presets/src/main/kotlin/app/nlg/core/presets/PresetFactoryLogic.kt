package app.nlg.core.presets

/**
 * History for "Rückgängig" (undo) in the Presets Factory (docs/15 §3.2): the last [limit] states. A control drag counts as
 * one change: [begin] remembers the state before the drag once, further values of the same drag store nothing until [end].
 */
class LookHistory<T>(private val limit: Int = 30) {
    private val states = ArrayDeque<T>()
    private var inGesture = false

    val canUndo: Boolean get() = states.isNotEmpty()
    val size: Int get() = states.size

    /** State before a single change (tapping a choice). */
    fun push(before: T) {
        if (inGesture) return
        states.addLast(before)
        while (states.size > limit) states.removeFirst()
    }

    /** Start of a drag (control): only the state before the first value counts. */
    fun begin(before: T) {
        if (inGesture) return
        push(before)
        inGesture = true
    }

    fun end() {
        inGesture = false
    }

    /** Return the last state (and remove it from the history); null = nothing to undo. */
    fun undo(): T? {
        inGesture = false
        return states.removeLastOrNull()
    }

    fun clear() {
        states.clear()
        inGesture = false
    }
}

/** Names for new presets (docs/15 §3.3). */
object PresetNames {
    /**
     * Suggestion from the film name and the most noticeable change ("Warm 400 · Push 1"); if the name already exists,
     * "(2)", "(3)" … is appended.
     */
    fun suggest(film: String, detail: String?, existing: Collection<String>): String =
        unique(if (detail.isNullOrBlank()) film else "$film · $detail", existing)

    /** [name] or with a counter if already taken (case does not matter). */
    fun unique(name: String, existing: Collection<String>): String {
        val taken = existing.map { it.trim().lowercase() }.toSet()
        val base = name.trim()
        if (base.lowercase() !in taken) return base
        var n = 2
        while ("$base ($n)".lowercase() in taken) n++
        return "$base ($n)"
    }

    /** Same name (case and whitespace at the edges do not matter). */
    fun same(a: String, b: String) = a.trim().lowercase() == b.trim().lowercase()

    /**
     * Own preset that would be overwritten when saving under [name] (after confirmation); [except] = the preset
     * that is itself being saved right now. Factory presets (films) do not count: they stay, saving always creates
     * a copy as an own preset.
     */
    fun clash(name: String, presets: Collection<UserPreset>, except: String? = null): UserPreset? =
        presets.firstOrNull { it.id != except && same(it.name, name) }
}
