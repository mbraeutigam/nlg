package app.nlg.core.settings

/** Features that the release build can leave out through the switches nlg.release.* in gradle.properties; debug has all. */
object AppFeatures {
    /** Whether "Standort speichern" (save location) including its options is offered. */
    const val LOCATION: Boolean = BuildConfig.LOCATION
}
