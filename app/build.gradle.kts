plugins {
    id("com.android.application") version "8.12.0"
    id("org.jetbrains.kotlin.android") version "2.1.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.20"
}
android {
    namespace="org.mobilerf"
    compileSdk=36
    ndkVersion="28.2.13676358"
    externalNativeBuild { cmake { path=file("../Decoder/CMakeLists.txt"); version="3.22.1" } }
    defaultConfig {
        applicationId="org.mobilerf"
        minSdk=29
        targetSdk=36
        versionCode=13
        versionName="0.6.1"
        testInstrumentationRunner="org.mobilerf.Check"
    }
    compileOptions {
        sourceCompatibility=JavaVersion.VERSION_17
        targetCompatibility=JavaVersion.VERSION_17
    }
    buildFeatures { compose=true }
}
dependencies {
    implementation("androidx.concurrent:concurrent-futures:1.2.0")
    implementation(platform("androidx.compose:compose-bom:2026.03.00"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.material3:material3:1.4.0")
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
