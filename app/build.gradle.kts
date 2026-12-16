plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.ytm.cmdwidget"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.ytm.cmdwidget"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0-mvp3"
    }

    buildFeatures {
        compose = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.compose.ui:ui:1.6.7")
    implementation("androidx.compose.material3:material3:1.2.1")
    // Jetpack Glance pour le widget Android natif
    implementation("androidx.glance:glance-appwidget:1.1.0")
    implementation("androidx.glance:glance-material3:1.1.0")
    // Extraction de la couleur dominante des pochettes
    implementation("androidx.palette:palette-ktx:1.0.0")
    // Sauvegarde locale (Likes, Dislikes, Style actif)
    implementation("androidx.datastore:datastore-preferences:1.1.1")
}
