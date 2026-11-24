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
        versionCode = 3
        versionName = "0.3.0-etapa04"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            buildConfigField("boolean", "IS_DEMO_MODE", "false")
            buildConfigField("String", "BUILD_MODE_LABEL", "\"DEBUG\"")
            buildConfigField("String", "BLE_SERVICE_UUID", "\"UNCONFIGURED\"")
            buildConfigField("String", "BLE_SOS_EVENT_CHAR_UUID", "\"UNCONFIGURED\"")
            buildConfigField("String", "BLE_DEVICE_STATUS_CHAR_UUID", "\"UNCONFIGURED\"")
            buildConfigField("String", "BLE_APP_COMMAND_CHAR_UUID", "\"UNCONFIGURED\"")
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
            buildConfigField("String", "BLE_SERVICE_UUID", "\"UNCONFIGURED\"")
            buildConfigField("String", "BLE_SOS_EVENT_CHAR_UUID", "\"UNCONFIGURED\"")
            buildConfigField("String", "BLE_DEVICE_STATUS_CHAR_UUID", "\"UNCONFIGURED\"")
            buildConfigField("String", "BLE_APP_COMMAND_CHAR_UUID", "\"UNCONFIGURED\"")
            buildConfigField("String", "BACKEND_BASE_URL", "\"DEMO_MOCK_LOCAL\"")
            buildConfigField("int", "COORDINATE_RETENTION_HOURS", "96")
            buildConfigField("int", "PROTOCOL_VERSION", "1")
        }
        release {
            isMinifyEnabled = false
            buildConfigField("boolean", "IS_DEMO_MODE", "false")
            buildConfigField("String", "BUILD_MODE_LABEL", "\"RELEASE\"")
            buildConfigField("String", "BLE_SERVICE_UUID", "\"UNCONFIGURED\"")
            buildConfigField("String", "BLE_SOS_EVENT_CHAR_UUID", "\"UNCONFIGURED\"")
            buildConfigField("String", "BLE_DEVICE_STATUS_CHAR_UUID", "\"UNCONFIGURED\"")
            buildConfigField("String", "BLE_APP_COMMAND_CHAR_UUID", "\"UNCONFIGURED\"")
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

    sourceSets {
        getByName("test").assets.srcDir("$projectDir/schemas")
        getByName("androidTest").assets.srcDir("$projectDir/schemas")
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// Impede condição de corrida no arquivo compartilhado de schema do Room (schemas/.../3.json)
// quando múltiplas variantes (debug, demo, release) executam KSP na mesma invocação Gradle.
tasks.configureEach {
    if (name == "kspDemoKotlin") {
        mustRunAfter("kspDebugKotlin")
    }
    if (name == "kspReleaseKotlin") {
        mustRunAfter("kspDebugKotlin", "kspDemoKotlin")
    }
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
    implementation(libs.play.services.location)
    implementation(libs.kotlinx.coroutines.android)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.sqlite.jdbc)

    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
