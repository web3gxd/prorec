plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
val speech = providers.gradleProperty("speech").orNull == "true"
android {
    namespace = "dev.sona.recorder"
    compileSdk = 37
    ndkVersion = "25.2.9519653"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "4.1.2"
        }
    }
    defaultConfig {
        applicationId = "dev.sona.recorder"
        minSdk = 29
        targetSdk = 37
        versionCode = 7
        versionName = "1.4.0"
        if (speech) ndk { abiFilters.add("arm64-v8a") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    sourceSets["main"].kotlin.srcDir(if (speech) "src/speech/java" else "src/basic/java")
    if (speech) {
        sourceSets["main"].assets.srcDir("speech-local/assets")
        sourceSets["main"].jniLibs.srcDir("speech-local/jniLibs")
        sourceSets["androidTest"].assets.srcDir("speech-local/fixtures")
        sourceSets["androidTest"].kotlin.srcDir("src/speech/test")
        androidResources.noCompress += listOf("tzf", "onnx")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release { signingConfig = signingConfigs.getByName("debug") }
    }
}
dependencies {
    if (speech) implementation(files("speech-local/sherpa.aar"))
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.compose.ui:ui:1.12.0")
    implementation("androidx.compose.foundation:foundation:1.12.0")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    constraints { implementation("androidx.tracing:tracing:1.2.0") }
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
