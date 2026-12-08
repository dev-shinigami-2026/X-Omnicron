pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "x-omnicron"

include(":core", ":desktop")
// Build machines without the Android SDK (e.g. ARM runners) build the desktop app with -Pxo.skipAndroid=true.
if (providers.gradleProperty("xo.skipAndroid").orNull != "true") include(":android")
