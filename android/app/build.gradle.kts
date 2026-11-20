plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "br.edu.pulseirasos.android"
    compileSdk = 35

    defaultConfig {
        applicationId = providers.gradleProperty("pulseiraSos.applicationId")
            .orElse("br.edu.pulseirasos.android.dev")
            .get()
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0-etapa02"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            buildConfigField("boolean", "IS_DEMO_MODE", "false")
            buildConfigField("String", "BUILD_MODE_LABEL", "\"DEBUG\"")
            buildConfigField("String", "BLE_SERVICE_UUID", "\"UNCONFIGURED\"")
            buildConfigField("String", "BACKEND_BASE_URL", "\"UNCONFIGURED\"")
            buildConfigField("int", "COORDINATE_RETENTION_HOURS", "96")
            buildConfigField("int", "PROTOCOL_VERSION", "1")
        }
        create("demo") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".demo"
            versionNameSuffix = "-demo"
            matchingFallbacks += listOf("debug")
            buildConfigField("boolean", "IS_DEMO_MODE", "true")
            buildConfigField("String", "BUILD_MODE_LABEL", "\"DEMO\"")
            buildConfigField("String", "BLE_SERVICE_UUID", "\"DEMO_MOCK_UNCONFIGURED\"")
            buildConfigField("String", "BACKEND_BASE_URL", "\"DEMO_MOCK_LOCAL\"")
            buildConfigField("int", "COORDINATE_RETENTION_HOURS", "96")
            buildConfigField("int", "PROTOCOL_VERSION", "1")
        }
        release {
            isMinifyEnabled = false
            buildConfigField("boolean", "IS_DEMO_MODE", "false")
            buildConfigField("String", "BUILD_MODE_LABEL", "\"RELEASE\"")
            buildConfigField("String", "BLE_SERVICE_UUID", "\"UNCONFIGURED\"")
            buildConfigField("String", "BACKEND_BASE_URL", "\"UNCONFIGURED\"")
            buildConfigField("int", "COORDINATE_RETENTION_HOURS", "96")
            buildConfigField("int", "PROTOCOL_VERSION", "1")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.kotlinx.coroutines.android)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
