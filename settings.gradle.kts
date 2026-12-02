pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "NLG"

include(
    ":app",
    ":core:engine",
    ":core:camera",
    ":core:presets",
    ":core:media",
    ":core:models",
    ":core:design",
    ":core:lookui",
    ":core:settings",
    ":feature:viewfinder",
    ":feature:gallery",
    ":feature:darkroom",
    ":feature:settings",
)
