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
    }

    // Robolectric reads the merged manifest and resources to run the app's components in tests.
    testOptions.unitTests.isIncludeAndroidResources = true
}

dependencies {
    // Plays saved videos (docs/offline-video-plan.md).
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")

    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.4.1")
}
