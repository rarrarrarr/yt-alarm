import com.android.build.api.artifact.SingleArtifact
import java.net.URI
import java.security.MessageDigest
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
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

// The yt-dlp the app bundles: a stable release pinned by version and SHA-256 (scripts/update-bundled-ytdlp.sh
// checks its signature and writes the pin). It replaces youtubedl-android's own res/raw/ytdlp, which is old enough
// that YouTube refuses it, so a fresh install's first download works without updating yt-dlp first.
val ytDlpPin = Properties().apply { file("ytdlp.properties").reader().use { load(it) } }
val bundledYtDlp: String = ytDlpPin.getProperty("version")

/** Downloads the pinned yt-dlp (kept in Gradle's cache folder), checks its SHA-256, and puts it in res/raw. */
abstract class BundleYtDlp : DefaultTask() {
    @get:Input abstract val version: Property<String>
    @get:Input abstract val sha256: Property<String>
    @get:Internal abstract val cacheDir: DirectoryProperty
    @get:OutputDirectory abstract val resDir: DirectoryProperty

    private fun sha256Of(f: File) = f.inputStream().use { input ->
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 16)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }

    @TaskAction fun bundle() {
        val expected = sha256.get()
        val cached = cacheDir.file("${version.get()}/yt-dlp").get().asFile
        if (!cached.exists() || sha256Of(cached) != expected) {
            cached.parentFile.mkdirs()
            val part = File(cached.path + ".part")
            val url = "https://github.com/yt-dlp/yt-dlp/releases/download/${version.get()}/yt-dlp"
            URI(url).toURL().openStream().use { input -> part.outputStream().use { input.copyTo(it) } }
            val got = sha256Of(part)
            if (got != expected) {
                part.delete()
                throw GradleException("yt-dlp ${version.get()} from GitHub has SHA-256 $got, not the pinned $expected")
            }
            part.renameTo(cached)
        }
        val out = resDir.file("raw/ytdlp").get().asFile
        out.parentFile.mkdirs()
        cached.copyTo(out, overwrite = true)
    }
}

val bundleYtDlp = tasks.register<BundleYtDlp>("bundleYtDlp") {
    version = bundledYtDlp
    sha256 = ytDlpPin.getProperty("sha256")
    cacheDir = File(gradle.gradleUserHomeDir, "caches/yt-alarm/yt-dlp")
    resDir = layout.buildDirectory.dir("generated/ytdlp/res")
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
        // YtDlpUpdater.BUNDLED: the version of the yt-dlp bundled above.
        buildConfigField("String", "YTDLP_BUNDLED", "\"$bundledYtDlp\"")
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

    // The UI is Jetpack Compose (docs/decisions.md, "UI").
    buildFeatures.compose = true
    buildFeatures.buildConfig = true

    // Release builds are shrunk and obfuscated by R8; what it must keep is in proguard-rules.pro.
    buildTypes.getByName("release") {
        isMinifyEnabled = true
        isShrinkResources = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }

    // Lint fails the build on any warning. There's no baseline: the one it had emptied out, so every warning is fixed
    // or disabled below with its reason.
    lint {
        warningsAsErrors = true
        // These report newer releases, not problems in the code: Dependabot proposes the updates, and targetSdk
        // is raised on purpose.
        disable += setOf("AndroidGradlePluginVersion", "GradleDependency", "NewerVersionAvailable", "OldTargetApi")
        // commit(), not apply(), is deliberate: a setting must be on disk before the process can end (AlarmScheduler).
        disable += "ApplySharedPref"
    }

    // Robolectric reads the merged manifest and resources to run the app's components in tests.
    testOptions.unitTests.isIncludeAndroidResources = true
    // Robolectric loads its native Android runtime: allowed outright, as JDK 25 asks, rather than warned about.
    // The sun.misc.Unsafe warning stays on purpose: DataStore's bundled protobuf needs Unsafe (with
    // --sun-misc-unsafe-memory-access=deny, 177 tests fail, 2026-12-09). A JDK that denies it by default breaks these
    // tests until DataStore moves off it. Only the JVM that runs them: the app on the phone is unaffected.
    testOptions.unitTests.all { it.jvmArgs("--enable-native-access=ALL-UNNAMED") }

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
    // The app's own res/raw/ytdlp wins over the library's.
    onVariants { variant -> variant.sources.res?.addGeneratedSourceDirectory(bundleYtDlp, BundleYtDlp::resDir) }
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
    // Versions: gradle/libs.versions.toml.
    // Plays saved videos (docs/decisions.md, "Saved videos and yt-dlp").
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    // Downloads videos with yt-dlp, which it bundles with Python.
    implementation(libs.youtubedl)
    // Runs the downloads: in the background, when there's a network, and again after a restart.
    implementation(libs.work.runtime)
    // The UI: Jetpack Compose with Material 3 (docs/decisions.md). The BOM picks the Compose libraries' versions.
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.activity.compose)
    // Kotlin helpers for Android's own classes, such as String.toUri().
    implementation(libs.core.ktx)
    // Runs a screen's refresh only while it's showing.
    implementation(libs.lifecycle.runtime.compose)
    // Each screen's state lives in a ViewModel (ScreenViewModel.kt); viewModel() gets it in Compose.
    implementation(libs.lifecycle.viewmodel.compose)
    // Settings, saved as files that announce their changes (docs/decisions.md, "Storage and direct boot").
    implementation(libs.datastore.preferences)
    // Dependency injection (docs/decisions.md, "Code layout and Hilt"): Hilt, its code generated by KSP. hilt-work
    // makes the workers (@HiltWorker); hilt-lifecycle-viewmodel-compose gives screens their ViewModels
    // (hiltViewModel()).
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    // Checks the signature on yt-dlp updates (YtDlpUpdater).
    implementation(libs.bouncycastle.bcpg)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    // Hilt in Robolectric tests (@HiltAndroidTest): the app's real classes, with fakes where a test needs them.
    testImplementation(libs.hilt.android.testing)
    kspTest(libs.hilt.compiler)
    // Runs DownloadWorker in tests (TestWorkerBuilder).
    testImplementation(libs.work.testing)
    // Drives Compose screens in Robolectric tests.
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.uiautomator)
    // Memory leaks: debug builds watch destroyed screens and services (LeakCanary turns its own heap dumps and
    // notifications off while tests run), and each device test fails if one leaked (DeviceTest.leaks).
    debugImplementation(libs.leakcanary.android)
    androidTestImplementation(libs.leakcanary.android.instrumentation)
}
