plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Firma: si existen las variables de entorno (GitHub Actions secrets) se usa la llave de release,
// si no, se usa la llave de depuración para que siempre salga un APK instalable.
val ksFile = System.getenv("ROLLO_KEYSTORE")?.let { file(it) }

android {
    namespace = "com.rollo36.camara"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.rollo36.camara"
        minSdk = 26
        targetSdk = 35
        versionCode = (System.getenv("ROLLO_VERSION_CODE") ?: "1").toInt()
        versionName = System.getenv("ROLLO_VERSION_NAME") ?: "1.0"
    }

    signingConfigs {
        if (ksFile != null && ksFile.exists()) {
            create("release") {
                storeFile = ksFile
                storePassword = System.getenv("ROLLO_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ROLLO_KEY_ALIAS")
                keyPassword = System.getenv("ROLLO_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { viewBinding = true }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    val camerax = "1.4.1"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    implementation("androidx.camera:camera-video:$camerax")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    testImplementation("junit:junit:4.13.2")
}

tasks.withType<Test>().configureEach {
    System.getProperty("samples.in")?.let { systemProperty("samples.in", it) }
    System.getProperty("samples.out")?.let { systemProperty("samples.out", it) }
    testLogging { showStandardStreams = true }
}
