plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    buildFeatures { buildConfig = true }
    buildToolsVersion = "36.0.0"
    namespace = "de.phonerevive.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "de.phonerevive.app"
        // Android 4.4 (KitKat) ist das älteste unterstützte System
        minSdk = 19
        // Bewusst 28: erlaubt BOINC, Projekt-Programme aus dem App-Verzeichnis auszuführen (W^X ab 29),
        // und vermeidet Hintergrund-Einschränkungen, die für einen Kiosk-Satelliten keinen Sinn ergeben.
        // Android 14+ installiert Apps ab targetSdk 23, das reicht.
        //noinspection ExpiredTargetSdkVersion
        targetSdk = 28
        versionCode = (project.findProperty("versionCode") as String?)?.toInt() ?: 1
        versionName = (project.findProperty("versionName") as String?) ?: "1.0.0"
        multiDexEnabled = true
        vectorDrawables.generatedDensities("mdpi", "hdpi", "xhdpi", "xxhdpi")
    }

    signingConfigs {
        // Feste Debug-Signatur im Repo, damit Updates über verschiedene Build-Rechner hinweg passen.
        // Für eigene Releases: RELEASE_STORE_FILE usw. als Gradle-Properties setzen.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        create("release") {
            val store = project.findProperty("RELEASE_STORE_FILE") as String?
            if (store != null) {
                storeFile = file(store)
                storePassword = project.findProperty("RELEASE_STORE_PASSWORD") as String?
                keyAlias = project.findProperty("RELEASE_KEY_ALIAS") as String?
                keyPassword = project.findProperty("RELEASE_KEY_PASSWORD") as String?
            } else {
                initWith(getByName("debug"))
            }
        }
    }

    buildTypes {
        getByName("debug") {
            // Auch Debug wird verkleinert: Bouncy Castle allein hätte sonst über 64k Methoden
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    packaging {
        // BOINC-Client liegt als lib*.so in jniLibs und muss entpackt werden, damit er startbar ist
        jniLibs.useLegacyPackaging = true
        resources.excludes += setOf("META-INF/versions/**", "META-INF/*.kotlin_module", "META-INF/LICENSE*", "META-INF/BCKEY.*")
    }

    lint {
        checkDependencies = true
        abortOnError = true
        disable += setOf("ExpiredTargetSdkVersion", "OldTargetApi", "MissingTranslation", "SetTextI18n", "HardcodedText",
            "WakelockTimeout", "Wakelock", "BatteryLife", "ProtectedPermissions", "QueryAllPackagesPermission",
            "LockedOrientationActivity", "SourceLockedOrientationActivity", "ObsoleteSdkInt", "UnusedResources",
            "IconMissingDensityFolder", "IconLocation", "IconDensities", "GradleDependency", "NewerVersionAvailable",
            "AndroidGradlePluginVersion", "UseKtx", "DiscouragedApi", "CustomSplashScreen", "SetJavaScriptEnabled",
            "TrustAllX509TrustManager", "PrivateApi", "SdCardPath", "InlinedApi", "ScopedStorage", "UnsafeProtectedBroadcastReceiver",
            "Overdraw", "ClickableViewAccessibility", "ViewConstructor", "DrawAllocation", "StaticFieldLeak", "MissingPermission",
            "LaunchActivityFromNotification", "ExportedReceiver", "ExportedContentProvider",
            "QueryPermissionsNeeded", "SpUsage", "UnspecifiedRegisterReceiverFlag", "Instantiatable", "InvalidPackage")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_1_8)
    }
}

dependencies {
    implementation(project(":core"))
    // Nur für Android 4.4: mehrere DEX-Dateien laden
    implementation("androidx.multidex:multidex:2.0.1")
    // Wake-Word auf dem Gerät (microWakeWord-Modelle); 2.16.1 ist die letzte Version mit minSdk 19
    implementation("org.tensorflow:tensorflow-lite:2.16.1")
}
