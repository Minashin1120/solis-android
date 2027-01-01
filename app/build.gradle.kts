import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

fun loadKeystoreProps(filePath: String): Properties? {
    val file = rootProject.file(filePath)
    if (!file.exists()) return null
    return Properties().apply {
        file.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.solis.sns"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.solis.sns"
        minSdk = 26
        targetSdk = 35
        versionCode = 25
        versionName = "1.0.24"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        create("release") {
            val envStorePath = System.getenv("SOLIS_RELEASE_KEYSTORE_PATH")
            val envStorePass = System.getenv("SOLIS_RELEASE_KEYSTORE_PASSWORD")
            val envKeyAlias = System.getenv("SOLIS_RELEASE_KEY_ALIAS")
            val envKeyPass = System.getenv("SOLIS_RELEASE_KEY_PASSWORD")

            val localProps = loadKeystoreProps("signing/local.keystore.properties")
            val ciProps = loadKeystoreProps("signing/keystore.properties")

            when {
                !envStorePath.isNullOrBlank() &&
                    !envStorePass.isNullOrBlank() &&
                    !envKeyAlias.isNullOrBlank() &&
                    !envKeyPass.isNullOrBlank() -> {
                    storeFile = rootProject.file(envStorePath)
                    storePassword = envStorePass
                    keyAlias = envKeyAlias
                    keyPassword = envKeyPass
                }
                localProps != null -> {
                    storeFile = rootProject.file(localProps.getProperty("storeFile"))
                    storePassword = localProps.getProperty("storePassword")
                    keyAlias = localProps.getProperty("keyAlias")
                    keyPassword = localProps.getProperty("keyPassword")
                }
                ciProps != null -> {
                    storeFile = rootProject.file(ciProps.getProperty("storeFile"))
                    storePassword = ciProps.getProperty("storePassword")
                    keyAlias = ciProps.getProperty("keyAlias")
                    keyPassword = ciProps.getProperty("keyPassword")
                }
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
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
        unitTests {
            isReturnDefaultValues = true
            isIncludeAndroidResources = true
            all {
                it.systemProperty(
                    "robolectric.dependency.repo.url",
                    "https://maven-central.storage-download.googleapis.com/maven2",
                )
            }
        }
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
        disable += setOf("GradleDependency", "OldTargetApi", "AndroidGradlePluginVersion")
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.incremental", "true")
    arg("room.generateKotlin", "true")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.exifinterface)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.coil.compose)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.androidx.room.testing)
    testImplementation(libs.robolectric)
}
