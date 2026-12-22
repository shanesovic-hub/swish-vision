plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Unsigned Play bundle. No private keys or publication steps run on the build host.
val buildNumber = requireNotNull(providers.gradleProperty("playVersionCode").orNull?.toIntOrNull()) {
    "Pass -PplayVersionCode=54 or a higher unused code"
}
require(buildNumber in 54..2100000000)

android {
    namespace = "com.houseofswish.swishvision"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.houseofswish.swishvision"
        minSdk = 26
        targetSdk = 36
        versionCode = buildNumber
        versionName = "0.1.$buildNumber"
    }

    // The shot chart / progress script is shared with the Swish Quest website (web/public/js/svstats.js).
    sourceSets["main"].assets.srcDirs("src/main/assets", "../web/public/js")

    sourceSets["release"].res.srcDir("src/store/res")
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = null
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    androidResources {
        noCompress += "tflite" // the model is memory-mapped straight from the APK
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.annotation:annotation-experimental:1.4.1")

    val camerax = "1.4.1"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")

    // LiteRT is TensorFlow Lite's successor (same org.tensorflow.lite code); unlike TF Lite 2.16 its
    // native libraries support 16 KB memory pages, which Google Play requires.
    val litert = "1.4.0"
    implementation("com.google.ai.edge.litert:litert:$litert")
    implementation("com.google.ai.edge.litert:litert-gpu:$litert")
    implementation("com.google.ai.edge.litert:litert-gpu-api:$litert")

    testImplementation("junit:junit:4.13.2")
}
