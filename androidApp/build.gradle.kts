import java.util.Properties

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeCompiler)
}

val appVersionName = providers.gradleProperty("ghostnotes.versionName").get()
val appVersionCode = providers.gradleProperty("ghostnotes.versionCode").get().toInt()

/*
 * Release signing (docs/RELEASE.md). The keystore never lives in the repository: its location and passwords come
 * from `keystore.properties` in the project root (git-ignored) or from environment variables (CI):
 *   storeFile / GHOSTNOTES_KEYSTORE, storePassword / GHOSTNOTES_KEYSTORE_PASSWORD,
 *   keyAlias / GHOSTNOTES_KEY_ALIAS, keyPassword / GHOSTNOTES_KEY_PASSWORD.
 * Without them `assembleRelease` still builds, unsigned (and says so).
 */
val signingProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}
fun signingValue(key: String, env: String): String? =
    signingProps.getProperty(key)?.takeIf { it.isNotBlank() } ?: providers.environmentVariable(env).orNull?.takeIf { it.isNotBlank() }
val releaseStoreFile = signingValue("storeFile", "GHOSTNOTES_KEYSTORE")
val hasReleaseSigning = releaseStoreFile != null && signingValue("storePassword", "GHOSTNOTES_KEYSTORE_PASSWORD") != null &&
    signingValue("keyAlias", "GHOSTNOTES_KEY_ALIAS") != null

android {
    namespace = "com.ghostnotes.android"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "com.ghostnotes.app"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFile!!)
                storePassword = signingValue("storePassword", "GHOSTNOTES_KEYSTORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "GHOSTNOTES_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "GHOSTNOTES_KEY_PASSWORD") ?: signingValue("storePassword", "GHOSTNOTES_KEYSTORE_PASSWORD")
                enableV1Signing = false // minSdk 26: APK Signature Scheme v2+ only
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
            ndk { debugSymbolLevel = "SYMBOL_TABLE" }
        }
        /*
         * The release build (R8, shrunk resources, not debuggable) signed with the debug key, installable next to
         * the store app: what device testing should use, because R8 problems only show up in minified builds.
         */
        create("qa") {
            initWith(getByName("release"))
            applicationIdSuffix = ".qa"
            versionNameSuffix = "-qa"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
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
        // Robolectric runs the real app (Application, MainActivity, Compose UI, SQLite) on the JVM.
        unitTests.isIncludeAndroidResources = true
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }

    // Store uploads: one app bundle; Play builds per-device APKs from it (language, density and ABI splits).
    bundle {
        language { enableSplit = true }
        density { enableSplit = true }
        abi { enableSplit = true }
    }
}

dependencies {
    implementation(projects.sharedUi)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.koin.android)
    implementation(libs.compose.ui)
    implementation(libs.compose.runtime)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.test.core)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

// Says so when a release is built without a keystore (configuration-cache safe: only a local flag is captured).
tasks.matching { it.name == "assembleRelease" || it.name == "bundleRelease" }.configureEach {
    val unsigned = !hasReleaseSigning
    doFirst {
        if (unsigned) logger.warn("Ghost Notes: no release keystore configured (keystore.properties or GHOSTNOTES_KEYSTORE…); this release build is UNSIGNED. See docs/RELEASE.md.")
    }
}

// The qa build exists to be installed on devices; its unit tests would only repeat the debug ones (same code).
androidComponents {
    beforeVariants(selector().withBuildType("qa")) { variant ->
        variant.hostTests.values.forEach { it.enable = false }
    }
}
