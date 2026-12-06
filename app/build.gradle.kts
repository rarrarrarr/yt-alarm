import com.android.build.api.artifact.SingleArtifact

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The version comes from git, so every build says which commit it is: the version code is the number of
// commits (it only goes up along main), and the name adds the commit, plus "-dirty" for uncommitted changes.
// CI has to check out the whole history (fetch-depth: 0) for the count to be right.
fun git(vararg args: String): String? = runCatching {
    providers.exec {
        commandLine("git", *args)
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim()
}.getOrNull()
val commitCount = git("rev-list", "--count", "HEAD")?.toIntOrNull()
val appVersionCode = commitCount ?: 1
val appVersionName = if (commitCount == null) {
    "1.0-unknown" // not a git checkout, or no git
} else {
    val dirty = !git("status", "--porcelain", "--untracked-files=no").isNullOrEmpty()
    "1.0.$commitCount-${git("rev-parse", "--short", "HEAD")}" + if (dirty) "-dirty" else ""
}

android {
    namespace = "com.ytalarm"
    // 37.2, not 37.0: Compose 1.13 needs a compileSdk of 37.1 or later (SDK package platforms;android-37.2).
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "com.ytalarm"
        minSdk = 29
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
        // Device tests (app/src/androidTest): ./gradlew connectedDebugAndroidTest
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // youtubedl-android bundles Python for four ABIs. Keep the phone's and the emulator's, each in an APK of its
    // own (app-arm64-v8a-release.apk, app-x86_64-release.apk), so neither carries the other's Python.
    splits.abi {
        isEnable = true
        reset()
        include("arm64-v8a", "x86_64")
        isUniversalApk = false
    }

    // youtubedl-android runs Python from its native libraries as files, so they have to be unpacked
    // at install (the manifest's extractNativeLibs="true").
    packaging.jniLibs.useLegacyPackaging = true
    // Bouncy Castle's jars each carry the same license and module files, which can't all go in the APK.
    packaging.resources.excludes += listOf("META-INF/LICENSE.md", "META-INF/versions/*/OSGI-INF/MANIFEST.MF")

    // The UI is Jetpack Compose (docs/compose-plan.md).
    buildFeatures.compose = true

    // Release builds are shrunk and obfuscated by R8; what it must keep is in proguard-rules.pro.
    buildTypes.getByName("release") {
        isMinifyEnabled = true
        isShrinkResources = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }

    // Robolectric reads the merged manifest and resources to run the app's components in tests.
    testOptions.unitTests.isIncludeAndroidResources = true

    // The release key, kept out of the repo (README, "Signing"): from Gradle properties (~/.gradle/gradle.properties)
    // or environment variables of the same names (CI). Without them, release builds are unsigned and debug builds
    // use the SDK's debug key, as before.
    fun secret(name: String) =
        providers.gradleProperty(name).orElse(providers.environmentVariable(name)).orNull?.takeIf { it.isNotBlank() }
    // On Windows the password can instead be in a file encrypted for your Windows account (DPAPI), so it's never
    // stored in plain text: SIGNING_STORE_PASSWORD_DPAPI_FILE names the file, which PowerShell decrypts here.
    fun dpapiPassword(): String? {
        val path = secret("SIGNING_STORE_PASSWORD_DPAPI_FILE") ?: return null
        check(System.getProperty("os.name").startsWith("Windows")) {
            "SIGNING_STORE_PASSWORD_DPAPI_FILE works on Windows only; elsewhere give SIGNING_STORE_PASSWORD"
        }
        val run = providers.exec {
            commandLine(
                "powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
                // What ConvertTo-SecureString does, in plain .NET: the file is the DPAPI-encrypted password (UTF-16)
                // in hex. Not the cmdlet itself: started from PowerShell 7, Gradle passes on 7's module path, and
                // Windows PowerShell 5.1 then can't load the cmdlet's module.
                "\$h = [IO.File]::ReadAllText(\$env:YTALARM_DPAPI_FILE).Trim(); " +
                    "\$b = [byte[]]::new(\$h.Length / 2); " +
                    "for (\$i = 0; \$i -lt \$b.Length; \$i++) { \$b[\$i] = [Convert]::ToByte(\$h.Substring(2 * \$i, 2), 16) }; " +
                    "[void][Reflection.Assembly]::Load('System.Security, Version=4.0.0.0, Culture=neutral, PublicKeyToken=b03f5f7f11d50a3a'); " +
                    "[Text.Encoding]::Unicode.GetString([Security.Cryptography.ProtectedData]::Unprotect(\$b, \$null, 'CurrentUser'))",
            )
            // The path goes in by environment, not in the command, so no quoting can break it.
            environment("YTALARM_DPAPI_FILE", file(path).absolutePath)
            isIgnoreExitValue = true // reported below, in words
        }
        return run.standardOutput.asText.get().trimEnd('\r', '\n').takeIf { it.isNotEmpty() }
            ?: error(
                "SIGNING_STORE_PASSWORD_DPAPI_FILE: couldn't decrypt $path (made by another Windows user or PC?). " +
                    "PowerShell said: " + run.standardError.asText.get().lineSequence().firstOrNull { it.isNotBlank() },
            )
    }
    val storeFile = secret("SIGNING_STORE_FILE")
    if (storeFile != null) {
        val release = signingConfigs.create("release") {
            this.storeFile = file(storeFile)
            storePassword = secret("SIGNING_STORE_PASSWORD") ?: dpapiPassword()
            keyAlias = secret("SIGNING_KEY_ALIAS")
            // keytool's PKCS12 keystores (its default) use one password for the store and the key.
            keyPassword = secret("SIGNING_KEY_PASSWORD") ?: storePassword
        }
        buildTypes {
            getByName("release").signingConfig = release
            // Debug builds too: Android only installs an update signed with the same key, so with one key debug
            // and release builds install over each other, keeping the alarm and saved videos.
            getByName("debug").signingConfig = release
        }
    }
}

// R8 rewrites each release's mapping.txt, which a crash's stack trace needs to be read. Keep a copy of each,
// named by version, in mappings/ (outside build/, so a clean doesn't delete them; not in git).
androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        val cap = variant.name.replaceFirstChar { it.uppercase() }
        val keep = tasks.register<Copy>("keep${cap}Mapping") {
            from(variant.artifacts.get(SingleArtifact.OBFUSCATION_MAPPING_FILE))
            into(rootProject.layout.projectDirectory.dir("mappings"))
            rename { "$appVersionName-mapping.txt" }
        }
        tasks.matching { it.name == "minify${cap}WithR8" }.configureEach { finalizedBy(keep) }
    }
}

dependencies {
    // Plays saved videos (docs/offline-video-plan.md).
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
    // Downloads videos with yt-dlp, which it bundles with Python. Pinned: YtDlpUpdater (Phase 4) writes into its folder.
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    // Runs the downloads: in the background, when there's a network, and again after a restart.
    implementation("androidx.work:work-runtime:2.12.0")
    // The UI: Jetpack Compose with Material 3 (docs/compose-plan.md). The BOM picks the Compose libraries' versions.
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.activity:activity-compose:1.13.0")
    // Runs a screen's refresh only while it's showing.
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    // Checks the signature on yt-dlp updates (YtDlpUpdater).
    implementation("org.bouncycastle:bcpg-jdk18on:1.87")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    // Runs DownloadWorker in tests (TestWorkerBuilder).
    testImplementation("androidx.work:work-testing:2.12.0")
    // Drives Compose screens in Robolectric tests.
    testImplementation(platform("androidx.compose:compose-bom:2026.12.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.4.1")
}
