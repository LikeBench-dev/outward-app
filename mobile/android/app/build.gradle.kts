import java.util.Properties

plugins {
    id("com.android.application")
    kotlin("android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val outwardVersion = Properties().apply {
    rootProject.file("version.properties").inputStream().use { load(it) }
}
val outwardCode = providers.gradleProperty("outwardVersionCode").orNull ?: outwardVersion.getProperty("VERSION_CODE")
val outwardName = providers.gradleProperty("outwardVersionName").orNull ?: outwardVersion.getProperty("VERSION_NAME")
require(outwardCode.toInt() > 0 && Regex("[0-9]+\\.[0-9]+\\.[0-9]+-[a-z]+[0-9]+").matches(outwardName))

val validateBetaSigner by tasks.registering {
    doLast {
        require(listOf("OUTWARD_BETA_KEYSTORE", "OUTWARD_BETA_STORE_PASSWORD", "OUTWARD_BETA_KEY_ALIAS", "OUTWARD_BETA_KEY_PASSWORD")
            .all { !System.getenv(it).isNullOrBlank() }) { "Beta requires the explicit LOCAL TEST signer environment; no fallback signing." }
        require(file(System.getenv("OUTWARD_BETA_KEYSTORE")).isFile) { "Beta test keystore is missing." }
    }
}
tasks.matching { it.name == "preBetaBuild" }.configureEach { dependsOn(validateBetaSigner) }

android {
    namespace = "app.outward.android"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.outward.android"
        minSdk = 29
        targetSdk = 36
        versionCode = outwardCode.toInt()
        versionName = outwardName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    signingConfigs.getByName("debug") {
        storeFile = rootProject.file("../../.tools/android/debug.keystore")
    }
    val betaSigner = signingConfigs.create("betaValidation") {
        storeFile = System.getenv("OUTWARD_BETA_KEYSTORE")?.let { file(it) }
        storePassword = System.getenv("OUTWARD_BETA_STORE_PASSWORD")
        keyAlias = System.getenv("OUTWARD_BETA_KEY_ALIAS")
        keyPassword = System.getenv("OUTWARD_BETA_KEY_PASSWORD")
    }
    testBuildType = providers.gradleProperty("outwardTestBuildType").getOrElse("debug")
    buildTypes {
        release { isMinifyEnabled = false; isDebuggable = false }
        create("beta") {
            initWith(getByName("release"))
            signingConfig = betaSigner
            matchingFallbacks += listOf("release")
        }
    }
    packaging { jniLibs.useLegacyPackaging = true }
    sourceSets.getByName("main").assets.srcDir(rootProject.file("../../assets/flags"))
}

kotlin {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
}

dependencies {
    implementation(project(":core"))
    implementation(files("libs/libbox.aar"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.caverock:androidsvg-aar:1.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.04.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}
