import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

fun loadPropertiesIfPresent(relativePath: String): Properties = Properties().apply {
    val file = rootProject.file(relativePath)
    if (file.isFile) {
        file.inputStream().use(::load)
    }
}

fun buildConfigString(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

// 默认严格关闭个人密钥注入；仅在显式传入 -PpersonalBuild=true 时，才为作者自用设备从 local.secrets.properties 注入个人密钥。
val personalBuild: Boolean = providers
    .gradleProperty("personalBuild")
    .orNull
    ?.trim()
    ?.equals("true", ignoreCase = true) == true

val localSecretsProperties: Properties = if (personalBuild) {
    val secretsFile = rootProject.file("local.secrets.properties")
    if (secretsFile.isFile) {
        loadPropertiesIfPresent("local.secrets.properties")
    } else {
        logger.warn("[MiruEX] personalBuild=true 但未找到 local.secrets.properties，将不注入任何个人密钥。")
        Properties()
    }
} else {
    Properties()
}

val injectedVolcAppId = if (personalBuild) {
    localSecretsProperties.getProperty("volc.asr.appId", "").trim()
} else {
    ""
}
val injectedVolcAccessToken = if (personalBuild) {
    localSecretsProperties.getProperty("volc.asr.accessToken", "").trim()
} else {
    ""
}
val injectedVolcResourceId = if (personalBuild) {
    localSecretsProperties.getProperty("volc.asr.resourceId", "volc.seedasr.sauc.duration")
        .trim()
        .ifBlank { "volc.seedasr.sauc.duration" }
} else {
    "volc.seedasr.sauc.duration"
}

val resolvedVersionCode = providers.gradleProperty("appVersionCode").orNull?.trim()?.toIntOrNull() ?: 4
val resolvedVersionName = providers.gradleProperty("appVersionName").orNull?.trim()?.takeIf { it.isNotEmpty() } ?: "1.1.2"

// Release 签名配置：优先读取未入 Git 的 keystore.properties，其次读取 CI 环境变量
val keystoreProperties = loadPropertiesIfPresent("keystore.properties")
val releaseStoreFilePath = (
    keystoreProperties.getProperty("storeFile")
        ?: System.getenv("RELEASE_KEYSTORE_PATH")
        ?: ""
).trim()
val releaseStorePassword = (
    keystoreProperties.getProperty("storePassword")
        ?: System.getenv("RELEASE_KEYSTORE_PASSWORD")
        ?: ""
).trim()
val releaseKeyAlias = (
    keystoreProperties.getProperty("keyAlias")
        ?: System.getenv("RELEASE_KEY_ALIAS")
        ?: ""
).trim()
val releaseKeyPassword = (
    keystoreProperties.getProperty("keyPassword")
        ?: System.getenv("RELEASE_KEY_PASSWORD")
        ?: ""
).trim()
val releaseStoreFile = releaseStoreFilePath.takeIf { it.isNotEmpty() }?.let { rootProject.file(it) }
val hasReleaseSigning = releaseStoreFile != null &&
    releaseStoreFile.isFile &&
    releaseStorePassword.isNotEmpty() &&
    releaseKeyAlias.isNotEmpty() &&
    releaseKeyPassword.isNotEmpty()

if (personalBuild) {
    logger.lifecycle("[MiruEX] Build Mode: PERSONAL (local.secrets.properties injected — DO NOT DISTRIBUTE PUBLICLY)")
} else {
    logger.lifecycle("[MiruEX] Build Mode: PUBLIC (zero personal keys injected)")
}

android {
    namespace = "com.spatialmedia"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.local.spatialcinema"
        minSdk = 29
        targetSdk = 34
        versionCode = resolvedVersionCode
        versionName = resolvedVersionName

        buildConfigField("boolean", "IS_PERSONAL_BUILD", personalBuild.toString())
        buildConfigField("String", "DEFAULT_VOLC_ASR_APP_ID", buildConfigString(injectedVolcAppId))
        buildConfigField("String", "DEFAULT_VOLC_ASR_ACCESS_TOKEN", buildConfigString(injectedVolcAccessToken))
        buildConfigField("String", "DEFAULT_VOLC_ASR_RESOURCE_ID", buildConfigString(injectedVolcResourceId))

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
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

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

configurations.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "androidx.media3") {
            useVersion(libs.versions.media3.get())
        }
    }
}

tasks.register("verifyPublicBuildClean") {
    group = "verification"
    description = "Verify that a public release build does not inject any personal secrets."
    doLast {
        if (personalBuild || injectedVolcAppId.isNotEmpty() || injectedVolcAccessToken.isNotEmpty()) {
            throw GradleException(
                "安全检查失败：公开发版禁止开启 personalBuild 或注入任何个人密钥！请移除 -PpersonalBuild=true 后重试。"
            )
        }
        logger.lifecycle("[MiruEX] Security check PASSED: BuildConfig contains zero personal secrets.")
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.meta.spatial.sdk)
    implementation(libs.meta.spatial.sdk.toolkit)
    implementation(libs.meta.spatial.sdk.vr)
    implementation(libs.meta.spatial.sdk.compose)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.common)
    implementation(libs.jellyfin.media3.ffmpeg)
    implementation(libs.libass.media)
    implementation(libs.libass.kt)

    implementation(libs.okhttp)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
