import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.autoregistershift.simulator"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.autoregistershift.simulator"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "1.0.1"
    }

    // The simulator release and AutoDkCa share their existing private signer.
    // Configuration is optional for debug builds; release packaging fails closed.
    fun autodkcaSigning(): com.android.build.gradle.internal.dsl.SigningConfig? {
        val properties = Properties()
        val propertiesFile = rootProject.file("keystore/autodkca.properties")
        if (propertiesFile.isFile) propertiesFile.inputStream().use { properties.load(it) }
        fun setting(key: String, suffix: String): String? =
            providers.environmentVariable("AUTODKCA_$suffix").orNull
                ?.takeIf(String::isNotBlank)
                ?: properties.getProperty(key)?.takeIf(String::isNotBlank)
        val path = setting("storeFile", "STORE_FILE") ?: return null
        val password = setting("storePassword", "STORE_PASSWORD") ?: return null
        val alias = setting("keyAlias", "KEY_ALIAS") ?: return null
        val keyPasswordValue = setting("keyPassword", "KEY_PASSWORD") ?: return null
        val keystoreFile = rootProject.file(path)
        if (!keystoreFile.isFile) return null
        return signingConfigs.create("autodkca") {
            storeFile = keystoreFile
            storePassword = password
            keyAlias = alias
            keyPassword = keyPasswordValue
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }
    val distributionSigning = autodkcaSigning()
    val validateSimulatorReleaseSigning = tasks.register("validateSimulatorReleaseSigning") {
        doLast {
            check(distributionSigning != null) {
                "Simulator release requires the existing AutoDkCa keystore and private signing configuration. " +
                    "Configure keystore/autodkca.properties or AUTODKCA_* environment variables; " +
                    "unsigned output and debug signing fallback are disabled."
            }
        }
    }
    tasks.configureEach {
        if (name.startsWith("packageRelease") ||
            name in setOf("signReleaseBundle", "bundleRelease", "assembleRelease", "installRelease")) {
            dependsOn(validateSimulatorReleaseSigning)
        }
    }
    buildTypes {
        release {
            isDebuggable = false
            isJniDebuggable = false
            isMinifyEnabled = false
            signingConfig = distributionSigning
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
