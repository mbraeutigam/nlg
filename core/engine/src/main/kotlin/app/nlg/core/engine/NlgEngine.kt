package app.nlg.core.engine

/**
 * Access to the C++/Vulkan engine (engine/include/nlg/nlg.h).
 * M0: self-test – create a Vulkan device and have a compute shader run.
 */
object NlgEngine {
    init {
        System.loadLibrary("nlg_engine")
        // Order of the controls' float array: the engine's table and the app's table must be the same. If it differs,
        // verifyNative throws an IllegalStateException; because that happens in the object's initializer, it arrives
        // at the caller as ExceptionInInitializerError (cause: the IllegalStateException).
        FilmSettingFields.verifyNative(nativeFilmSettingNames())
    }

    /**
     * Loads the library (once per process) and checks the control table on the way; Viewfinder, Developer and
     * DarkroomSession load through this path.
     */
    internal fun load() = Unit

    /** Result of the self-test. */
    data class Status(
        val ok: Boolean,
        val engineVersion: String,
        val deviceName: String,
        val vulkanVersion: String,
        val computeOk: Boolean,
        val message: String,
    )

    /** Creates the engine, runs the self-test and releases it again. Do not call on the UI thread. */
    fun selfTest(): Status {
        val fields = nativeSelfTest().split('\u001f')
        fun get(i: Int) = fields.getOrElse(i) { "" }
        return Status(
            ok = get(0) == "1",
            engineVersion = get(1),
            deviceName = get(2),
            vulkanVersion = get(3),
            computeOk = get(4) == "1",
            message = get(5),
        )
    }

    /**
     * Color temperature in K from the camera's neutral color (SENSOR_NEUTRAL_COLOR_POINT) and its DNG color matrices
     * (docs/12 §9), like the development's raw stage. Matrices row by row (9 values), null = missing; cm1 is required.
     * Returns null if nothing can be estimated.
     */
    fun sceneCct(cm1: DoubleArray, cm2: DoubleArray?, cc1: DoubleArray?, cc2: DoubleArray?, illuminant1: Int,
                 illuminant2: Int, neutral: DoubleArray): Double? {
        val m = DoubleArray(36) { Double.NaN }
        listOf(cm1, cm2, cc1, cc2).forEachIndexed { k, a -> a?.takeIf { it.size >= 9 }?.copyInto(m, 9 * k, 0, 9) }
        return nativeSceneCct(m, illuminant1, illuminant2, neutral).takeIf { it > 0.0 }
    }

    /**
     * Core image of a lens for the selection (docs/42 §6.5): [lensJson] are the lens values (names as in the
     * "bokeh" entry of the adjustments), [signedRadius] the blur circle in pixels (< 0 behind, > 0 in front of the
     * focal plane, magnitude at most about 30). Returns the edge length and size × size × 3 values (red, green, blue per pixel,
     * 0 … 1, rows from the top); null on an error.
     */
    fun bokehKernel(lensJson: String, signedRadius: Float): Pair<Int, FloatArray>? {
        if (!EngineFeatures.BOKEH) return null
        val rgb = nativeBokehKernel(lensJson, signedRadius) ?: return null
        val size = kotlin.math.sqrt(rgb.size / 3.0).toInt()
        return if (size * size * 3 == rgb.size) size to rgb else null
    }

    /** Folder for translated shaders (pipeline cache); set before the first viewfinder. */
    fun setCacheDir(dir: String) = nativeSetCacheDir(dir)

    /** Write native crash reports to [dir] (signal handler); null switches off (M6, only on request). */
    fun crashReports(dir: String?) = nativeCrashReports(dir)

    /** Test: write a report without a crash; false if switched off. */
    fun crashTestWrite(): Boolean = nativeCrashTestWrite()

    /** Qualified names of the controls in the order of the engine array (nlg_film_setting_name). */
    internal fun filmSettingNames(): List<String> = nativeFilmSettingNames().asList()

    // private: internal names would be altered for JNI (name mangling)
    private external fun nativeFilmSettingNames(): Array<String>
    private external fun nativeBokehKernel(lensJson: String, signedRadius: Float): FloatArray?
    private external fun nativeSetCacheDir(dir: String)
    private external fun nativeCrashReports(dir: String?)
    private external fun nativeCrashTestWrite(): Boolean
    private external fun nativeSelfTest(): String
    private external fun nativeSceneCct(matrices: DoubleArray, ill1: Int, ill2: Int, neutral: DoubleArray): Double
}
