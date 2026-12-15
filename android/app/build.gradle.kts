plugins {
    id("com.android.application") version "8.13.2"
    id("org.jetbrains.kotlin.android") version "2.2.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.20"
    id("org.jetbrains.kotlin.plugin.serialization") version "2.2.20"
}

android {
    namespace = "dev.serverlauncher"
    compileSdk = 36
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    ndkVersion = "27.2.12479018"
    defaultConfig {
        applicationId = "dev.serverlauncher"
        minSdk = 26
        targetSdk = 36
        // CI allocates the version before building the AAB so the bundle and split APKs agree.
        versionCode = providers.gradleProperty("releaseVersionCode").getOrElse("1").toInt()
            .also { require(it in 1..2_100_000_000) { "Invalid Android release version code" } }
        versionName = providers.gradleProperty("releaseVersionName").getOrElse("0.0.1")
            .also { require(it.matches(Regex("""[0-9]+[.][0-9]+[.][0-9]+"""))) { "Use a numeric release tag" } }
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    buildFeatures { compose = true }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "rules.pro")
        }
    }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    implementation(platform("androidx.compose:compose-bom:2025.10.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.navigation:navigation-compose:2.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("net.java.dev.jna:jna:5.17.0@aar")
}

for (variant in listOf("debug", "release")) {
    val name = variant.replaceFirstChar { it.uppercase() }
    val core = rootProject.file("../crates/android_core")
    val native = tasks.register<Exec>("build${name}Core") {
        inputs.files(core.resolve("src"), core.resolve("Cargo.toml"), core.resolve("Cargo.lock"),
            core.resolve("bindgen.rs"), rootProject.file("build-core.sh"))
        outputs.dirs("build/$variant/uniffi", "build/$variant/jniLibs")
        environment("ANDROID_NDK_HOME", android.sdkDirectory.resolve("ndk/${android.ndkVersion}"))
        commandLine("sh", rootProject.file("build-core.sh"), variant)
    }
    android.sourceSets[variant].apply {
        java.srcDir("build/$variant/uniffi")
        jniLibs.srcDir("build/$variant/jniLibs")
    }
    tasks.matching { it.name == "pre${name}Build" }.configureEach { dependsOn(native) }
}
