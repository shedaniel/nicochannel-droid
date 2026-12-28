plugins {
    alias(libs.plugins.android)
    alias(libs.plugins.kotlin)
    alias(libs.plugins.compose)
    alias(libs.plugins.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "me.shedaniel.nicochannel"
    compileSdk = 35
    defaultConfig {
        applicationId = "me.shedaniel.nicochannel"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }
    testOptions.unitTests.isIncludeAndroidResources = true
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(platform(libs.bom))
    implementation(libs.core)
    implementation(libs.activity)
    implementation(libs.runtime)
    implementation(libs.viewmodel)
    implementation(libs.material)
    implementation(libs.icons)
    implementation(libs.adaptive)
    implementation(libs.window)
    implementation(libs.navigation)
    implementation(libs.room)
    implementation(libs.roomKtx)
    implementation(libs.okhttp)
    implementation(libs.json)
    implementation(libs.coroutines)
    implementation(libs.coil)
    implementation(libs.coilNetwork)
    implementation(libs.exoplayer)
    implementation(libs.hls)
    implementation(libs.mediaUi)
    implementation(libs.session)
    implementation(libs.work)
    implementation(libs.preferences)
    implementation(libs.security)
    ksp(libs.roomCompiler)

    testImplementation("org.robolectric:robolectric:4.13")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation(libs.junit)
    testImplementation(libs.coroutinesTest)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.turbine)
    testImplementation(libs.roomTesting)
    testImplementation(libs.workTesting)
}
