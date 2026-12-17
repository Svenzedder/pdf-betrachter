plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "de.svenzedder.pdfbetrachter"
    compileSdk = 35

    defaultConfig {
        applicationId = "de.svenzedder.pdfbetrachter"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "1.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Zum einfachen Installieren ohne eigenen Schlüssel mit dem Debug-Schlüssel signiert.
            signingConfig = signingConfigs.getByName("debug")
        }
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
    // PDFium: rendert PDFs und öffnet auch passwortgeschützte Dateien.
    implementation("io.legere:pdfiumandroid:1.0.35")
}
