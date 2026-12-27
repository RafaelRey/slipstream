// Self-instrumenting, so it outlives the reinstalls and clears it puts Slipstream through.
plugins {
    alias(libs.plugins.android.test)
}

val app = rootDir.resolve("app")

android {
    namespace = "io.github.cfraz89.slipstream.scenarios"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        minSdk = 33
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    targetProjectPath = ":slipstream"
    experimentalProperties["android.experimental.self-instrumenting"] = true
    sourceSets["main"].kotlin.directories += app.resolve("scenarios").path
}

dependencies {
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.androidx.test.uiautomator)
}
