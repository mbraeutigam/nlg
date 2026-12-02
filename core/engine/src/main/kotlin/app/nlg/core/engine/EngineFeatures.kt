package app.nlg.core.engine

/** Features that are in the app depending on the build type. */
object EngineFeatures {
    /** Bokeh including the depth map; not included in the release build (NLG_BOKEH in engine/CMakeLists.txt). */
    const val BOKEH: Boolean = BuildConfig.BOKEH
}
