plugins {
    id("com.android.application")
}

android {
    namespace = "com.ytalarm"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.ytalarm"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
        // Device tests (app/src/androidTest): ./gradlew connectedDebugAndroidTest
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // youtubedl-android bundles Python for four ABIs: keep the phone's and the emulator's.
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    // youtubedl-android runs Python from its native libraries as files, so they have to be unpacked
    // at install (the manifest's extractNativeLibs="true").
    packaging.jniLibs.useLegacyPackaging = true
    // Bouncy Castle's jars each carry the same license and module files, which can't all go in the APK.
    packaging.resources.excludes += listOf("META-INF/LICENSE.md", "META-INF/versions/*/OSGI-INF/MANIFEST.MF")

    // Robolectric reads the merged manifest and resources to run the app's components in tests.
    testOptions.unitTests.isIncludeAndroidResources = true
}

dependencies {
    // Plays saved videos (docs/offline-video-plan.md).
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
    // Downloads videos with yt-dlp, which it bundles with Python. Pinned: YtDlpUpdater (Phase 4) writes into its folder.
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    // Runs the downloads: in the background, when there's a network, and again after a restart.
    implementation("androidx.work:work-runtime:2.12.0")
    // Material 3 widgets and theme (switches, buttons, dialogs, time picker, bottom sheet), in the mockups' colours.
    implementation("com.google.android.material:material:1.14.0")
    // Checks the signature on yt-dlp updates (YtDlpUpdater).
    implementation("org.bouncycastle:bcpg-jdk18on:1.87")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    // Runs DownloadWorker in tests (TestWorkerBuilder).
    testImplementation("androidx.work:work-testing:2.12.0")

    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.4.1")
}
