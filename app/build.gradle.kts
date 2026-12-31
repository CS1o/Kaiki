plugins {
    id("com.android.application")
}

android {
    namespace = "io.github.cs1o.kaiki"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.cs1o.kaiki"
        minSdk = 31
        targetSdk = 36
        versionCode = 13
        versionName = "2.0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Hier steht mit Absicht kein Schlüssel. Ohne weiteres Zutun unterschreibt Android Studio mit dem Testschlüssel
    // dieses Rechners. Eine Veröffentlichung entsteht über „Build > Generate Signed App Bundle or APK“, dort wird der
    // eigene, geheime Schlüssel ausgewählt.
    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = false
            // Gleicher Quelltext soll überall die gleiche APK ergeben
            vcsInfo.include = false
        }
    }

    // Google würde hier eine nur für Google lesbare Liste der Bibliotheken in die APK legen
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    // Geprüft wird die Fassung, die auch auf dem Handy landet
    testBuildType = "release"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Die App selbst hat außer der Standardbibliothek von Kotlin keine Fremdbibliotheken, also auch keine versteckte Werbung und kein Tracking.
// Das hier steckt nur im Testprogramm und landet nie in der fertigen APK.
dependencies {
    androidTestImplementation("androidx.test:runner:1.5.2")
    androidTestImplementation("junit:junit:4.13.2")
}

// Der Testlauf installiert die App und entfernt sie danach samt Regeln. Das darf nie ein echtes Handy treffen.
val adbTool = androidComponents.sdkComponents.adb
tasks.configureEach {
    if (name.startsWith("connected") && name.endsWith("AndroidTest")) {
        val tool = adbTool
        // Die Startkonfiguration „Testlauf“ legt den Emulator fest. Dann stören andere Geräte nicht, etwa ein Fernseher im WLAN
        val fixed = providers.environmentVariable("ANDROID_SERIAL")
        doFirst {
            if (fixed.orNull?.startsWith("emulator-") == true) return@doFirst
            val process = ProcessBuilder(tool.get().asFile.path, "devices").redirectErrorStream(true).start()
            val phones = process.inputStream.bufferedReader().readLines()
                .filter { it.contains('\t') }
                .map { it.substringBefore('\t') }
                .filterNot { it.startsWith("emulator-") }
            check(phones.isEmpty()) { "Bitte erst das Handy abstecken ($phones). Der Testlauf gehört nur in den Emulator." }
        }
    }
}
