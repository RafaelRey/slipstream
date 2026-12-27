// Slipstream, on the public SDK, for any phone with wireless debugging.
import java.security.KeyStore

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose)
}

val app = rootDir.resolve("app")

/** HEAD's commit, read from .git directly: the build image has no git. */
fun gitCommit(): String {
    System.getenv("GITHUB_SHA")?.let { return it }
    var git = rootDir.parentFile.resolve(".git")
    // A worktree's .git names its real directory.
    if (git.isFile) git = File(git.readText().trim().removePrefix("gitdir: "))
    val head = git.resolve("HEAD").takeIf { it.exists() }?.readText()?.trim() ?: return ""
    if (!head.startsWith("ref: ")) return head
    val ref = head.removePrefix("ref: ")
    // Branches live in the main repository's directory, shared by worktrees.
    val common = git.resolve("commondir").takeIf { it.exists() }?.let { git.resolve(it.readText().trim()) } ?: git
    return listOf(git, common).firstNotNullOfOrNull { dir -> dir.resolve(ref).takeIf { it.exists() }?.readText()?.trim() }
        ?: common.resolve("packed-refs").takeIf { it.exists() }?.readLines()
            ?.firstOrNull { it.endsWith(" $ref") }?.substringBefore(' ')
        ?: ""
}

// Sentry's DSN, kept out of the repo: from the environment (the Justfile loads slipstream's .env).
// It replaces the empty one in app/res, as a build type's resources override main's.
val sentryRes = layout.buildDirectory.dir("generated/sentry-res").get().asFile
sentryRes.resolve("values").mkdirs()
sentryRes.resolve("values/sentry.xml").writeText(
    """
    |<resources>
    |    <string name="sentry_dsn" translatable="false">${System.getenv("SENTRY_DSN").orEmpty()}</string>
    |    <string name="git_commit" translatable="false">${gitCommit().take(7)}</string>
    |</resources>
    |""".trimMargin(),
)

// Android Auto's protocol (app/aa-proto), as protobuf-lite Java, by protoc from Maven Central.
val protoc: Configuration by configurations.creating
val aaProtoOut = layout.buildDirectory.dir("generated/aa-proto").get().asFile
val aaProto = tasks.register<Exec>("aaProto") {
    val src = app.resolve("aa-proto")
    inputs.dir(src)
    outputs.dir(aaProtoOut)
    doFirst {
        aaProtoOut.mkdirs()
        val exe = protoc.singleFile.apply { setExecutable(true) }
        commandLine(
            listOf(exe.path, "--proto_path=$src", "--java_out=lite:$aaProtoOut") +
                src.listFiles { f -> f.extension == "proto" }!!.map { it.path },
        )
    }
}

// The release key (release.jks, its password in keystore.pass), where there is one, so local
// builds and GitHub releases update each other.
val keys = File(System.getenv("SLIPSTREAM_KEYS") ?: "${System.getProperty("user.home")}/.config/slipstream")
val releaseKey = keys.resolve("release.jks").takeIf { it.exists() }

val robolectricImage = configurations.create("robolectricImage") { isTransitive = false }
val robolectricAndroid = tasks.register<Sync>("robolectricAndroid") {
    from(robolectricImage)
    into(layout.buildDirectory.dir("robolectric"))
}

android {
    namespace = "io.github.cfraz89.slipstream"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    ndkVersion = "29.0.14206865"
    defaultConfig {
        applicationId = "io.github.cfraz89.slipstream"
        minSdk = 33
        targetSdk = 36
        versionCode = 20
        versionName = "0.10.0-dev"
        // CI's build number, and a version other than versionName for dev, beta, test and local builds.
        System.getenv("SLIPSTREAM_BUILD")?.takeIf { it.isNotEmpty() }?.let { versionCode = it.toInt() }
        System.getenv("SLIPSTREAM_VERSION")?.takeIf { it.isNotEmpty() }?.let { versionName = it }
        ndk.abiFilters += rootProject.extra["abi"] as String
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures {
        compose = true
        aidl = true
    }
    // raw/aa_privkey is the head unit key every open Android Auto receiver ships, public already.
    lint { disable += "PackagedPrivateKey" }
    sourceSets["main"].apply {
        manifest.srcFile(app.resolve("AndroidManifest.xml"))
        kotlin.directories += app.resolve("src").path
        aidl.directories += app.resolve("src").path
        java.directories += aaProtoOut.path
        res.directories += app.resolve("res").path
        jniLibs.directories += (rootProject.extra["nativeLibs"] as File).path
    }
    // Run on an emulator: slipstream-android/emulator-tests.
    sourceSets["androidTest"].kotlin.directories += app.resolve("android-test").path
    sourceSets["androidTest"].manifest.srcFile(app.resolve("android-test/AndroidManifest.xml"))
    // On the JVM: just slipstream-unit-test.
    sourceSets["test"].kotlin.directories += app.resolve("unit-test").path
    testOptions.unitTests.isIncludeAndroidResources = true
    testOptions.unitTests.all {
        // Robolectric's own download has no retries.
        it.dependsOn(robolectricAndroid)
        it.systemProperty("robolectric.offline", "true")
        it.systemProperty("robolectric.dependency.dir", robolectricAndroid.get().destinationDir.path)
        // CI runs gradle -q.
        it.testLogging.quiet {
            events(org.gradle.api.tasks.testing.logging.TestLogEvent.FAILED)
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }
    sourceSets["debug"].res.directories += sentryRes.path
    sourceSets["release"].res.directories += sentryRes.path
    signingConfigs {
        if (releaseKey != null) {
            create("release") {
                storeFile = releaseKey
                storePassword = keys.resolve("keystore.pass").readText().trim()
                keyPassword = storePassword
                keyAlias = KeyStore.getInstance(releaseKey, storePassword!!.toCharArray())
                    .aliases().nextElement()
            }
        }
    }
    buildTypes {
        release {
            // JNI calls back into Native.Callbacks by name.
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs["debug"]
        }
    }
}

tasks.named("preBuild") { dependsOn(":cargoNdk", aaProto) }

dependencies {
    implementation(project(":ui"))
    implementation(project(":launcher"))
    implementation(libs.bundles.compose)
    implementation(libs.androidx.navigation.navigation.compose)

    implementation(libs.androidx.annotation.annotation)
    implementation(files(fileTree(app.resolve("libs/sentry")) { include("*.aar", "*.jar") }))
    implementation(libs.androidx.core.core)
    implementation(libs.androidx.lifecycle.lifecycle.common.java8)
    implementation(libs.androidx.lifecycle.lifecycle.process)
    implementation(libs.protobuf.javalite)
    protoc("com.google.protobuf:protoc:${libs.versions.protobuf.get()}:linux-x86_64@exe")

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    robolectricImage(libs.robolectric.android)
}
