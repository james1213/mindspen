plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

android {
    namespace = "app.mindspen.android"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "app.mindspen.android"
        minSdk = 26
        targetSdk = 36
        versionCode = 27
        versionName = "0.11.0"
    }

    // Podpis wersji release (opcjonalny): ścieżka i hasła w ~/.gradle/gradle.properties, nigdy w repozytorium:
    //   mindspen.keystore=C:/Users/ja/mindspen-release.jks
    //   mindspen.keystorePassword=…   mindspen.keyAlias=mindspen   mindspen.keyPassword=…
    val keystore = providers.gradleProperty("mindspen.keystore").orNull
    signingConfigs {
        if (keystore != null) {
            create("release") {
                storeFile = file(keystore)
                storePassword = providers.gradleProperty("mindspen.keystorePassword").get()
                keyAlias = providers.gradleProperty("mindspen.keyAlias").getOrElse("mindspen")
                keyPassword = providers.gradleProperty("mindspen.keyPassword").get()
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            // 10.0.2.2 = komputer widziany z emulatora
            buildConfigField("String", "DEFAULT_SERVER_URL", "\"http://10.0.2.2:8080\"")
        }
        release {
            // Adres serwera podpowiadany na ekranie logowania; inny: -Pmindspen.serverUrl=https://…
            // (albo wpis w ~/.gradle/gradle.properties)
            val serverUrl = providers.gradleProperty("mindspen.serverUrl").getOrElse("https://mindspen.com")
            buildConfigField("String", "DEFAULT_SERVER_URL", "\"$serverUrl\"")
            if (keystore != null) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                // Wspólne przypadki testowe z kontraktu API
                it.systemProperty("fixtures.dir", rootProject.file("../api/fixtures").absolutePath)
                it.inputs.dir(rootProject.file("../api/fixtures"))
                // Zapis przykładów dla testu web: -Pfixtures.update=true (TransferTest.filesForWebApp)
                it.systemProperty("fixtures.update", providers.gradleProperty("fixtures.update").getOrElse("false"))
            }
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-process:2.11.1")
    implementation("androidx.navigation:navigation-compose:2.10.2")

    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("androidx.datastore:datastore-preferences:1.3.0")

    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("sh.calvin.reorderable:reorderable:3.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlin:kotlin-test")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core-ktx:1.7.0")
    testImplementation("androidx.room:room-testing:2.8.5")
    testImplementation("com.squareup.okhttp3:mockwebserver3:5.5.1")
}
