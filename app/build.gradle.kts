import java.util.Properties

plugins {
    id("com.android.application")
}

// Release signing. The keys never live in the project: they are read from the signing folder outside it -
// the Gradle property "antispam.signingDir", else the environment variable ANTISPAM_SIGNING_DIR, else
// %USERPROFILE%\.antispam-signing (see "Signing" in the README).
// keystore.properties in that folder picks the key: "active=true" = the dedicated release key (storeFile, passwords and
// alias in the same file), "active=false" = the original key of v0.7.x / v0.8.1+ (debug.keystore.backup in that folder),
// so updates install over the existing app and keep its data. An APK signed with the other key CANNOT be installed over
// one signed with this one: switch only on purpose. Fail closed: without that folder a release build stops with an error
// and is never signed with whatever debug key happens to be on the machine.
val signingDir: File = (providers.gradleProperty("antispam.signingDir").orNull ?: System.getenv("ANTISPAM_SIGNING_DIR"))
    ?.let { File(it) } ?: File(System.getProperty("user.home"), ".antispam-signing")
val signingProps = Properties().apply {
    File(signingDir, "keystore.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}
val useReleaseKey = signingProps.getProperty("active") == "true"
val releaseStore: File? = when {
    signingProps.isEmpty -> null
    useReleaseKey -> signingProps.getProperty("storeFile")?.let { File(signingDir, File(it).name) }
    else -> File(signingDir, "debug.keystore.backup")
}?.takeIf { it.isFile }
val signingProblem: String? = when {
    !signingDir.isDirectory -> "the signing folder $signingDir does not exist"
    signingProps.isEmpty -> "$signingDir has no keystore.properties"
    releaseStore == null -> "the keystore named by $signingDir\\keystore.properties is missing"
    else -> null
}

android {
    namespace = "ua.antispam.whocalls"
    compileSdk = 37

    defaultConfig {
        applicationId = "ua.antispam.whocalls"
        minSdk = 29
        targetSdk = 36
        versionCode = 30
        versionName = "0.12.8"
    }

    signingConfigs {
        if (releaseStore != null) {
            create("release") {
                storeFile = releaseStore
                if (useReleaseKey) {
                    storePassword = signingProps.getProperty("storePassword")
                    keyAlias = signingProps.getProperty("keyAlias")
                    keyPassword = signingProps.getProperty("keyPassword")
                } else {
                    // The original key is an Android debug keystore: its passwords are the well-known defaults.
                    storePassword = "android"
                    keyAlias = "androiddebugkey"
                    keyPassword = "android"
                }
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Personal side-load build (not for Google Play). Never the machine's debug key: see verifyReleaseSigning.
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            // No unit test may reach the network by accident (the opt-in live tests call the network code explicitly).
            all { test ->
                test.systemProperty("whocalls.noNetwork", "true")
                val optionalEnvironment = listOf(
                    "WHOCALLS_ANDROID10", "WHOCALLS_LIVE", "WHOCALLS_SCREENSHOTS",
                    "WHOCALLS_FIXTURES", "WHOCALLS_CAPTURED_FIXTURES",
                ).associateWith { providers.environmentVariable(it).orNull }
                optionalEnvironment.forEach { (name, value) ->
                    // Presence matters for path options: an explicitly empty path is not an absent option.
                    test.inputs.property("optional.$name.present", value != null)
                    test.inputs.property("optional.$name.value", value.orEmpty())
                }
                val optionalEnabled = optionalEnvironment.any { (name, value) ->
                    if (name == "WHOCALLS_ANDROID10" || name == "WHOCALLS_LIVE") value == "1"
                    else value != null
                }
                // Live responses, external fixtures/APKs and PNG output can change independently of sources.
                test.outputs.upToDateWhen { !optionalEnabled }
                test.outputs.doNotCacheIf("Optional tests depend on live services or external files") { optionalEnabled }
            }
        }
    }
}

// Fail closed: every release variant task waits for this check, so no release APK is built without the project's key.
val verifyReleaseSigning = tasks.register("verifyReleaseSigning") {
    val problem = signingProblem
    doLast {
        if (problem != null) throw GradleException("Release signing is not set up: $problem. See \"Signing\" in the README.")
    }
}
tasks.configureEach {
    if (name == "preReleaseBuild") dependsOn(verifyReleaseSigning)
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // Only for ScreenshotsTest, which renders the real views to PNG on the JVM.
    testImplementation("org.robolectric:robolectric:4.14.1")
}
