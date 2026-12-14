import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.autoregistershift"
    compileSdk = 35
    testBuildType = providers.gradleProperty("deviceTestBuildType").orElse("debug").get()

    defaultConfig {
        applicationId = "com.autoregistershift"
        minSdk = 26
        targetSdk = 35
        versionCode = 34
        versionName = "1.3.28"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Optional private properties and environment variables keep signing secrets
    // outside version control. An existing key must be retained for app updates.
    fun externalSigning(name: String): com.android.build.gradle.internal.dsl.SigningConfig? {
        val properties = Properties()
        val propertiesFile = rootProject.file("keystore/$name.properties")
        if (propertiesFile.isFile) propertiesFile.inputStream().use { properties.load(it) }
        fun setting(key: String, suffix: String): String? =
            providers.environmentVariable("${name.uppercase()}_$suffix").orNull
                ?.takeIf(String::isNotBlank)
                ?: properties.getProperty(key)?.takeIf(String::isNotBlank)
        val path = setting("storeFile", "STORE_FILE") ?: return null
        val password = setting("storePassword", "STORE_PASSWORD") ?: return null
        val alias = setting("keyAlias", "KEY_ALIAS") ?: return null
        val keyPasswordValue = setting("keyPassword", "KEY_PASSWORD") ?: return null
        val keystoreFile = rootProject.file(path)
        if (!keystoreFile.isFile) return null
        return signingConfigs.create(name) {
            storeFile = keystoreFile
            storePassword = password
            keyAlias = alias
            keyPassword = keyPasswordValue
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }
    val autodkcaSigning = externalSigning("autodkca")
    val releaseSigning = externalSigning("release")
    val validateAutodkcaDistributionSigning = tasks.register("validateAutodkcaDistributionSigning") {
        doLast {
            check(autodkcaSigning != null) {
                "AutoDkCa distribution requires its existing keystore and private signing configuration. " +
                    "Configure keystore/autodkca.properties or AUTODKCA_* environment variables; " +
                    "debug signing fallback is disabled."
            }
        }
    }
    tasks.configureEach {
        if (name in setOf("packageAutodkca", "signAutodkcaBundle", "bundleAutodkca", "assembleAutodkca")) {
            dependsOn(validateAutodkcaDistributionSigning)
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = false
            // Without explicit release signing, produce an unsigned artifact.
            signingConfig = releaseSigning
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        create("autodkca") {
            initWith(getByName("release"))
            applicationIdSuffix = ".autodkca"
            signingConfig = autodkcaSigning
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
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.01.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.datastore:datastore-preferences:1.1.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}
