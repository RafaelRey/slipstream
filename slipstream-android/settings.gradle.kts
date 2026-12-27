// The Android app over the slipstream core. Each module's script is in gradle/<module>/, pointing
// into app/; outputs go to the repo's target/gradle/.
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        // Google's mirror of Maven Central, which often answers 429 for Robolectric's 200 MB image.
        exclusiveContent {
            forRepository { maven("https://maven-central.storage-download.googleapis.com/maven2") }
            filter { includeModule("org.robolectric", "android-all-instrumented") }
        }
        mavenCentral()
    }
}

rootProject.name = "slipstream-android"

for (module in listOf("ui", "launcher", "slipstream", "scenarios")) {
    include(":$module")
    project(":$module").projectDir = file("gradle/$module")
}
