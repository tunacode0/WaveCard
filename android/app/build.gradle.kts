plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.github.tunacode0.wavecard"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "io.github.tunacode0.wavecard"
        minSdk = 29
        targetSdk = 36
        versionCode = 21
        versionName = "1.3.0-beta14"
        // Yalnızca geliştirme: release derlemesini telefondaki sürümün yanına ayrı paket olarak kurup denemek için
        if (providers.gradleProperty("wavecardSideBySide").isPresent) applicationIdSuffix = ".sidebyside"
    }

    // Release imzası: anahtar ve şifreler depoda DEĞİL, ~/.gradle/gradle.properties içinde
    signingConfigs {
        create("release") {
            val file = providers.gradleProperty("WAVECARD_STORE_FILE").orNull
            if (file != null) {
                storeFile = file(file)
                storePassword = providers.gradleProperty("WAVECARD_STORE_PASSWORD").get()
                keyAlias = providers.gradleProperty("WAVECARD_KEY_ALIAS").get()
                keyPassword = providers.gradleProperty("WAVECARD_KEY_PASSWORD").get()
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Yan yana test paketi küçültülmüş haliyle denenebilsin (yayın APK'sı etkilenmez)
            if (providers.gradleProperty("wavecardSideBySide").isPresent) isDebuggable = true
            signingConfig = if (providers.gradleProperty("WAVECARD_STORE_FILE").isPresent)
                signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
}

kotlin { jvmToolchain(17) }

dependencies {
    val bom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(bom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    // Ayarlar ekranındaki simgeler (R8 kullanılmayanları atar)
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.19.1")
    // Baseline profile'ı kurulumda uygular: kart kodu ilk açılışta yorumlanmak yerine önceden derlenmiş olur
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
}
