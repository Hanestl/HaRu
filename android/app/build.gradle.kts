import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val signingFile = providers.gradleProperty("haruSigningProperties").orNull?.let { rootProject.file(it) }
    ?: rootProject.file("key.properties")
val signing = Properties().apply { if (signingFile.exists()) signingFile.inputStream().use(::load) }

// Opt-in, isolated two-APK migration rehearsal. Never change normal debug/release IDs.
val upgradeProbe = providers.gradleProperty("haruUpgradeProbe").orNull
// Device regressions reset test state. Keep them out of the developer’s usual debug install.
val isolatedTests = providers.gradleProperty("haruIsolatedTests").orNull == "true"
require(!isolatedTests || upgradeProbe == null) { "Use separate builds for migration and regression tests" }
if (upgradeProbe != null) {
    require(upgradeProbe == "seed" || upgradeProbe == "verify")
    layout.buildDirectory.set(layout.projectDirectory.dir("build/probe-$upgradeProbe"))
}

val supportAssets = layout.buildDirectory.dir("generated/supportAssets")
val syncSupportAssets = tasks.register<Sync>("syncSupportAssets") {
    from(rootProject.file("..")) {
        include("LICENSE", "THIRD_PARTY_NOTICES.md", "PRIVACY.md")
    }
    into(supportAssets.map { it.dir("support") })
}
tasks.named("preBuild") { dependsOn(syncSupportAssets) }

android {
    namespace = "com.hanestl.flule34"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "com.hanestl.flule34"
        minSdk = 24
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        targetSdk = 37
        versionCode = 30100
        versionName = "3.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // The in-app language picker must work offline, even after an App Bundle install.
    bundle { language { enableSplit = false } }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    sourceSets.getByName("test").resources.directories.add(rootProject.file("../test/fixtures").absolutePath)
    if (providers.gradleProperty("haruLiveChecks").orNull == "true") {
        sourceSets.getByName("test").kotlin.directories.add(file("src/liveTest/kotlin").absolutePath)
        tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
            outputs.upToDateWhen { false }
            outputs.doNotCacheIf("Live site responses are not reproducible") { true }
        }
    }
    sourceSets.getByName("main").assets.directories.add(rootProject.file("../assets").absolutePath)
    sourceSets.getByName("main").assets.directories.add(supportAssets.get().asFile.absolutePath)
    if (upgradeProbe != null) {
        sourceSets.getByName("debug") {
            kotlin.directories.add(file("src/upgradeProbe/kotlin").absolutePath)
            manifest.srcFile("src/upgradeProbe/AndroidManifest.xml")
        }
    }
    if (signingFile.exists()) {
        signingConfigs.create("release") {
            storeFile = signingFile.parentFile.resolve("app").resolve(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }
    buildTypes {
        debug {
            applicationIdSuffix = when {
                upgradeProbe != null -> ".upgradecheck"
                isolatedTests -> ".regression.nativedebug"
                else -> ".nativedebug"
            }
            versionNameSuffix = "-native-dev"
            if (upgradeProbe != null) {
                buildConfigField("boolean", "SEED_UPGRADE", (upgradeProbe == "seed").toString())
                manifestPlaceholders["probeApplication"] = if (upgradeProbe == "seed")
                    "android.app.Application" else "com.hanestl.flule34.HaruApp"
            }
        }
        release {
            signingConfig = signingConfigs.findByName("release")
        }
    }
}

androidComponents {
    if (isolatedTests) {
        beforeVariants { variant -> if (variant.buildType != "debug") variant.enable = false }
    }
    if (upgradeProbe != null) {
        beforeVariants { variant -> if (variant.buildType != "debug") variant.enable = false }
        if (upgradeProbe == "seed") onVariants { variant ->
            variant.outputs.forEach { output ->
                output.versionCode.set(2052)
                output.versionName.set("2.7.0-seed")
            }
        }
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    val composeBom = platform("androidx.compose:compose-bom:2026.05.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.navigation:navigation-compose:2.10.2")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("androidx.datastore:datastore-preferences:1.3.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.jsoup:jsoup:1.24.1")
    implementation("io.coil-kt.coil3:coil-compose:3.7.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.11.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
    implementation("androidx.media3:media3-session:1.11.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.11.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213")
    testImplementation("com.squareup.okhttp3:mockwebserver:5.5.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    androidTestImplementation("com.squareup.okhttp3:mockwebserver:5.5.1")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
}
