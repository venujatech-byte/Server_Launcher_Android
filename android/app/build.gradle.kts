plugins {
    id("com.android.application") version "8.13.2"
    id("org.jetbrains.kotlin.android") version "2.2.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.20"
    id("org.jetbrains.kotlin.plugin.serialization") version "2.2.20"
}

// SDK 36 host UI tests require a Java 21 runtime and a separate instrumented Android SDK.
// Opt in explicitly; ordinary CI releases do not download Robolectric or run host-native tests.
val launcherUiTests = providers.gradleProperty("launcherUiTests").orNull == "true"

android {
    testOptions { unitTests.isIncludeAndroidResources = launcherUiTests }
    namespace = "dev.serverlauncher"
    compileSdk = 36
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    ndkVersion = "27.2.12479018"
    defaultConfig {
        applicationId = "dev.serverlauncher"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("boolean", "DEV_SCREENSHOTS", "false")
        minSdk = 26
        targetSdk = 36
        // CI allocates the version before building the AAB so the bundle and split APKs agree.
        versionCode = providers.gradleProperty("releaseVersionCode").getOrElse("1").toInt()
            .also { require(it in 1..2_100_000_000) { "Invalid Android release version code" } }
        versionName = providers.gradleProperty("releaseVersionName").getOrElse("0.0.1")
            .also { require(it.matches(Regex("""[0-9]+[.][0-9]+[.][0-9]+"""))) { "Use a numeric release tag" } }
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "rules.pro")
        }
        // Explicitly separate UI Review package; never part of bundleRelease.
        create("development") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
            applicationIdSuffix = ".screenshotdev"
            versionNameSuffix = "-ui-review"
            isDebuggable = false
            signingConfig = null
            buildConfigField("boolean", "DEV_SCREENSHOTS", "true")
        }
    }
}

dependencies {
    if (launcherUiTests) {
        add("testDebugImplementation", "org.robolectric:robolectric:4.16.1")
        add("testDebugImplementation", "androidx.compose.ui:ui-test-junit4:1.9.3")
        add("testDebugRuntimeOnly", "net.java.dev.jna:jna:5.17.0@jar")
    }
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2025.10.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.biometric:biometric:1.1.0")
    // Keep FragmentActivity compatible with ActivityResultRegistry request codes.
    implementation("androidx.fragment:fragment:1.8.9")
    implementation("androidx.navigation:navigation-compose:2.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("net.java.dev.jna:jna:5.17.0@aar")
}

if (launcherUiTests) {
    // Robolectric needs java.io access to close synthetic ParcelFileDescriptors on Java 21.
    tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
        if (name == "testDebugUnitTest") jvmArgs("--add-opens=java.base/java.io=ALL-UNNAMED")
    }
}

if (!launcherUiTests) {
    tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
        if (name == "compileDebugUnitTestKotlin") exclude("**/*RoboTest.kt")
    }
}

for (variant in listOf("debug", "release")) {
    val name = variant.replaceFirstChar { it.uppercase() }
    val core = rootProject.file("../crates/android_core")
    val native = tasks.register<Exec>("build${name}Core") {
        inputs.files(core.resolve("src"), core.resolve("Cargo.toml"), core.resolve("Cargo.lock"),
            core.resolve("bindgen"), rootProject.file("build-core.sh"))
        outputs.dirs("build/$variant/uniffi", "build/$variant/jniLibs")
        environment("ANDROID_NDK_HOME", android.sdkDirectory.resolve("ndk/${android.ndkVersion}"))
        commandLine("sh", rootProject.file("build-core.sh"), variant)
    }
    val consumers = if (variant == "release") listOf("release", "development") else listOf("debug")
    for (consumer in consumers) {
        android.sourceSets[consumer].apply {
            if (consumer == "development") java.srcDir("src/release/java")
            java.srcDir("build/$variant/uniffi")
            jniLibs.srcDir("build/$variant/jniLibs")
        }
        val preBuild = "pre${consumer.replaceFirstChar { it.uppercase() }}Build"
        tasks.matching { it.name == preBuild }.configureEach { dependsOn(native) }
    }
}
