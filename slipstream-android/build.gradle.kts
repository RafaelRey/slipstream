plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.compose) apply false
}

allprojects {
    layout.buildDirectory = rootDir.resolve("../target/gradle/$name")
}

// The native core, cross-built with the NDK, for both apps' jniLibs.
val emulator = providers.gradleProperty("emulator").isPresent
val abi = if (emulator) "x86_64" else "arm64-v8a"
extra["abi"] = abi
val nativeLibs: File = layout.buildDirectory.dir("cargo-jni/$abi").get().asFile
extra["nativeLibs"] = nativeLibs
tasks.register<Exec>("cargoNdk") {
    val repo = rootDir.parentFile
    val toolchain = rootDir.resolve("toolchain")
    workingDir = repo
    environment("CARGO_TARGET_DIR", repo.resolve("target/gradle-cargo"))
    val target = if (emulator) "x86_64_linux_android" else "aarch64_linux_android"
    environment("SLIPSTREAM_ABI", abi)
    environment("CMAKE_TOOLCHAIN_FILE_$target", toolchain.resolve("ndk.cmake"))
    // fdk-aac's log/log.h, which the NDK hasn't.
    environment("CFLAGS_$target", "-I${toolchain.resolve("include")}")
    environment("CXXFLAGS_$target", "-I${toolchain.resolve("include")}")
    commandLine(
        "cargo", "ndk", "-t", abi, "--platform", "30", "-o", nativeLibs,
        "build", "--release", "-p", "slipstream-android",
    )
    outputs.dir(nativeLibs)
    // Cargo knows what's changed.
    outputs.upToDateWhen { false }
}
