import java.io.File
import java.util.Properties
import org.gradle.api.GradleException

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

val localProps = Properties().apply {
    val localFile = rootProject.file("local.properties")
    if (localFile.exists()) {
        localFile.inputStream().use(::load)
    }
}

fun readConfigProp(name: String, defaultValue: String = ""): String =
    providers.gradleProperty(name).orNull
        ?: localProps.getProperty(name)
        ?: defaultValue

fun escapeBuildConfigString(raw: String): String =
    "\"" + raw.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

val hasGoogleServicesJson = listOf(
    "google-services.json",
    "src/debug/google-services.json",
    "src/release/google-services.json",
    "src/main/google-services.json",
).any { file(it).exists() }

if (hasGoogleServicesJson) {
    apply(plugin = "com.google.gms.google-services")
    // A variante demo opera 100% offline/local e não precisa estar registrada no google-services.json.
    tasks.matching { it.name.contains("DemoGoogleServices") }.configureEach {
        enabled = false
    }
}

val configuredBackendBaseUrl = readConfigProp("pulseiraSos.backendBaseUrl", "UNCONFIGURED")
val configuredWebPortalUrl = readConfigProp(
    "pulseiraSos.webPortalBaseUrl",
    "https://pulseira-sos.web.app",
)
val configuredFirebaseDbUrl = readConfigProp("pulseiraSos.firebase.databaseUrl", "")
val configuredFirebaseProjectId = readConfigProp("pulseiraSos.firebase.projectId", "pulseira-sos")
val configuredFirebaseAppId = readConfigProp("pulseiraSos.firebase.appId", "")
val configuredFirebaseApiKey = readConfigProp("pulseiraSos.firebase.apiKey", "")
val configuredFirebaseEmulatorHost = readConfigProp("pulseiraSos.firebase.emulatorHost", "")

val keystoreProps = Properties().apply {
    val keystoreFile = rootProject.file("keystore.properties")
    if (keystoreFile.exists()) {
        keystoreFile.inputStream().use(::load)
    }
}

fun readSigningValue(envName: String, propName: String): String? =
    System.getenv(envName)?.trim()?.takeIf { it.isNotEmpty() }
        ?: keystoreProps.getProperty(propName)?.trim()?.takeIf { it.isNotEmpty() }

val releaseStoreFilePath = readSigningValue("PULSEIRA_SOS_KEYSTORE_FILE", "storeFile")
val releaseStorePassword = readSigningValue("PULSEIRA_SOS_KEYSTORE_PASSWORD", "storePassword")
val releaseKeyAlias = readSigningValue("PULSEIRA_SOS_KEY_ALIAS", "keyAlias")
val releaseKeyPassword = readSigningValue("PULSEIRA_SOS_KEY_PASSWORD", "keyPassword")

val releaseKeystoreFile: File? = releaseStoreFilePath?.let { rawPath ->
    val candidate = File(rawPath)
    if (candidate.isAbsolute) candidate else rootProject.file(rawPath)
}

val hasReleaseSigningConfig: Boolean =
    releaseKeystoreFile != null &&
        releaseKeystoreFile.isFile &&
        !releaseStorePassword.isNullOrBlank() &&
        !releaseKeyAlias.isNullOrBlank() &&
        !releaseKeyPassword.isNullOrBlank()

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

    signingConfigs {
        create("release") {
            if (hasReleaseSigningConfig) {
                storeFile = releaseKeystoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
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
            buildConfigField("String", "BACKEND_BASE_URL", escapeBuildConfigString(configuredBackendBaseUrl))
            buildConfigField("String", "WEB_PORTAL_BASE_URL", escapeBuildConfigString(configuredWebPortalUrl))
            buildConfigField("String", "FIREBASE_DATABASE_URL", escapeBuildConfigString(configuredFirebaseDbUrl))
            buildConfigField("String", "FIREBASE_PROJECT_ID", escapeBuildConfigString(configuredFirebaseProjectId))
            buildConfigField("String", "FIREBASE_APP_ID", escapeBuildConfigString(configuredFirebaseAppId))
            buildConfigField("String", "FIREBASE_API_KEY", escapeBuildConfigString(configuredFirebaseApiKey))
            buildConfigField("String", "FIREBASE_EMULATOR_HOST", escapeBuildConfigString(configuredFirebaseEmulatorHost))
            buildConfigField("int", "COORDINATE_RETENTION_HOURS", "24")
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
            buildConfigField("String", "WEB_PORTAL_BASE_URL", "\"DEMO_MOCK_LOCAL\"")
            buildConfigField("String", "FIREBASE_DATABASE_URL", "\"\"")
            buildConfigField("String", "FIREBASE_PROJECT_ID", "\"\"")
            buildConfigField("String", "FIREBASE_APP_ID", "\"\"")
            buildConfigField("String", "FIREBASE_API_KEY", "\"\"")
            buildConfigField("String", "FIREBASE_EMULATOR_HOST", "\"\"")
            buildConfigField("int", "COORDINATE_RETENTION_HOURS", "24")
            buildConfigField("int", "PROTOCOL_VERSION", "1")
        }
        release {
            isMinifyEnabled = false
            if (hasReleaseSigningConfig) {
                signingConfig = signingConfigs.getByName("release")
            }
            buildConfigField("boolean", "IS_DEMO_MODE", "false")
            buildConfigField("String", "BUILD_MODE_LABEL", "\"RELEASE\"")
            buildConfigField("String", "BLE_SERVICE_UUID", "\"UNCONFIGURED\"")
            buildConfigField("String", "BLE_SOS_EVENT_CHAR_UUID", "\"UNCONFIGURED\"")
            buildConfigField("String", "BLE_DEVICE_STATUS_CHAR_UUID", "\"UNCONFIGURED\"")
            buildConfigField("String", "BLE_APP_COMMAND_CHAR_UUID", "\"UNCONFIGURED\"")
            buildConfigField("String", "BACKEND_BASE_URL", escapeBuildConfigString(configuredBackendBaseUrl))
            buildConfigField("String", "WEB_PORTAL_BASE_URL", escapeBuildConfigString(configuredWebPortalUrl))
            buildConfigField("String", "FIREBASE_DATABASE_URL", escapeBuildConfigString(configuredFirebaseDbUrl))
            buildConfigField("String", "FIREBASE_PROJECT_ID", escapeBuildConfigString(configuredFirebaseProjectId))
            buildConfigField("String", "FIREBASE_APP_ID", escapeBuildConfigString(configuredFirebaseAppId))
            buildConfigField("String", "FIREBASE_API_KEY", escapeBuildConfigString(configuredFirebaseApiKey))
            buildConfigField("String", "FIREBASE_EMULATOR_HOST", "\"\"")
            buildConfigField("int", "COORDINATE_RETENTION_HOURS", "24")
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

tasks.register("verifyReleaseSigningConfig") {
    group = "verification"
    description = "Verifica se a keystore e as credenciais de assinatura Release estão configuradas fora do Git."
    doFirst {
        if (hasReleaseSigningConfig) return@doFirst
        val missing = buildList {
            if (releaseStoreFilePath.isNullOrBlank()) {
                add("storeFile / PULSEIRA_SOS_KEYSTORE_FILE")
            } else if (releaseKeystoreFile == null || !releaseKeystoreFile.isFile) {
                add("arquivo keystore inexistente em '$releaseStoreFilePath'")
            }
            if (releaseStorePassword.isNullOrBlank()) add("storePassword / PULSEIRA_SOS_KEYSTORE_PASSWORD")
            if (releaseKeyAlias.isNullOrBlank()) add("keyAlias / PULSEIRA_SOS_KEY_ALIAS")
            if (releaseKeyPassword.isNullOrBlank()) add("keyPassword / PULSEIRA_SOS_KEY_PASSWORD")
        }
        throw GradleException(
            "Assinatura Release não configurada (${missing.joinToString(", ")}). " +
                "Copie android/keystore.properties.example para android/keystore.properties (ignorado pelo Git) " +
                "ou defina as variáveis de ambiente PULSEIRA_SOS_KEYSTORE_FILE, " +
                "PULSEIRA_SOS_KEYSTORE_PASSWORD, PULSEIRA_SOS_KEY_ALIAS e PULSEIRA_SOS_KEY_PASSWORD. " +
                "Consulte Docs/RELEASE_SIGNING_AND_ENV_GUIDE.md.",
        )
    }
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
    if (name in setOf("packageRelease", "assembleRelease", "bundleRelease", "signReleaseBundle")) {
        dependsOn("verifyReleaseSigningConfig")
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
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.database)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.sqlite.jdbc)

    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
