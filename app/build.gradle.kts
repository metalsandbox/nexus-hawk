plugins {
  alias(libs.plugins.android.application)
}

android {
    namespace = "com.example.nexushawk"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.example.nexushawk"
        minSdk = 25
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
    }

    val stableDebugKeystore = providers.gradleProperty("nexusHawkDebugKeystore").orNull
    if (stableDebugKeystore != null) {
        signingConfigs.getByName("debug") {
            storeFile = file(stableDebugKeystore)
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
      compose = false
      aidl = false
      buildConfig = false
      shaders = false
    }

    packaging {
      resources {
        excludes += "/META-INF/{AL2.0,LGPL2.1}"
      }
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(libs.webrtc)
    testImplementation(libs.junit)
}
