import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Signierdaten: Weder das Build-Skript noch der Quellcode-Ordner enthalten Zugangsdaten.
// local.properties (lokal, nicht weitergeben) zeigt mit `karoo.signing.file` auf eine Datei
// ausserhalb des Quellcodes, die karoo.keystore / karoo.keystore.password / karoo.key.alias /
// karoo.key.password enthaelt. Stehen diese Schluessel direkt in local.properties, gelten
// sie ebenfalls. Fehlt beides, entsteht eine unsignierte Release-APK.
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
val signingProperties = Properties().apply {
    putAll(localProperties)
    localProperties.getProperty("karoo.signing.file")?.let { path ->
        val file = File(path)
        if (file.exists()) file.inputStream().use { load(it) }
    }
}
val keystorePath: String? = signingProperties.getProperty("karoo.keystore")

android {
    namespace = "io.hammerhead.rollingpower"
    compileSdk = 34

    defaultConfig {
        // Eigene Installationskennung seit SegmentPacer 1.0. Die Kotlin-Pakete (namespace
        // oben) heissen weiterhin io.hammerhead.rollingpower — bewusst unveraendert, damit der
        // Code exakt der im Rennen gepruefte Stand bleibt. Wer die Kennung aendert, muss den
        // Planer (planer/karoo_plan_tool/device.py, PACKAGE) mitziehen.
        applicationId = "de.segmentpacer.karoo"
        minSdk = 26
        targetSdk = 34
        // SegmentPacer 1.0 entspricht dem Entwicklungsstand v3.1 (versionCode 4) der
        // Vorgaengerversion "Pacing & Power". Neue Kennung, deshalb Zaehlung neu ab 1.
        versionCode = 1
        versionName = "1.0"
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        if (keystorePath != null && file(keystorePath).exists()) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = signingProperties.getProperty("karoo.keystore.password")
                keyAlias = signingProperties.getProperty("karoo.key.alias")
                keyPassword = signingProperties.getProperty("karoo.key.password")
            }
        }
    }

    buildTypes {
        release {
            // Minify bleibt bewusst aus: karoo-ext serialisiert seine Modelle ueber
            // kotlinx.serialization. Ohne sorgfaeltig gepflegte ProGuard-Regeln bricht das
            // erst zur Laufzeit im Fahrbetrieb - der Groessengewinn steht in keinem
            // Verhaeltnis zu diesem Risiko. Nicht ohne Geraetetest umstellen.
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
        debug {
            isDebuggable = true
        }
    }

    // Sprechender Dateiname: SegmentPacer-1.0.apk statt app-release.apk.
    applicationVariants.all {
        val variant = this
        outputs.all {
            (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl).outputFileName =
                if (variant.buildType.name == "release") {
                    "SegmentPacer-${variant.versionName}.apk"
                } else {
                    "SegmentPacer-${variant.versionName}-${variant.buildType.name}.apk"
                }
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

configurations.all {
    resolutionStrategy.dependencySubstitution {
        substitute(module("io.hammerhead:karoo-ext")).using(module("com.github.hammerheadnav:karoo-ext:1.1.9"))
    }
}

dependencies {
    implementation("io.hammerhead:karoo-ext:1.1.9")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    // lifecycleScope fuer die Datei-I/O der Plan-Bibliothek. Version passend zu dem
    // lifecycle-runtime 2.6.2, das appcompat ohnehin mitbringt — keine Hochstufung.
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.6.2")
    implementation("com.jakewharton.timber:timber:5.0.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    // Androids org.json ist im android.jar nur ein Stub und wirft in lokalen Unit-Tests
    // "Method ... not mocked". Die echte Implementierung nur fuer Tests dazulegen ist
    // leichtgewichtiger als Robolectric und testet exakt dasselbe Format.
    testImplementation("org.json:json:20240303")
}
