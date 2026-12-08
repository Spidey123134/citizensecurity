plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.example.citizensecurity"
    compileSdk {
        version = release(37) { minorApiLevel = 0 }
    }
    buildToolsVersion = "37.0.0"
    defaultConfig {
        applicationId = "com.example.citizensecurity"
        minSdk = 26
        targetSdk = 37
        versionCode = 39
        versionName = "0.8.1"
        // Upgrade acceptance uses the installed older Application; normal tests use fixtures.
        testInstrumentationRunner = providers.gradleProperty("citizenSecurityTestRunner")
            .orElse("com.example.citizensecurity.testing.ReportTestRunner").get()
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    defaultConfig {
        val reportsService = providers.gradleProperty("citizenReportsServiceUrl").orElse("").get()
        require(reportsService.isEmpty() || reportsService.matches(Regex("https://[A-Za-z0-9.-]+(:[0-9]+)?/?"))) {
            "La dirección del servicio de reportes debe ser una URL base HTTPS."
        }
        buildConfigField("String", "REPORTS_SERVICE_URL", "\"${reportsService}\"")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { abortOnError = true }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core:domain"))
    implementation(project(":core:data"))
    implementation(libs.maplibre)
    constraints {
        implementation(libs.androidx.fragment) {
            because("MapLibre incorpora Fragment 1.8.9; Activity Result necesita una versión compatible.")
        }
    }
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.navigation.compose)
    implementation(libs.coroutines.android)
    implementation(libs.biometric)
    debugImplementation(libs.compose.ui.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    // Compose trae Espresso antiguo; 3.7 usa el servicio público de entrada en Android 17.
    androidTestImplementation(libs.androidx.test.espresso)
    androidTestImplementation(libs.androidx.test.uiautomator)
}
