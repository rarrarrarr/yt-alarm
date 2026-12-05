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
    }

    // Robolectric reads the merged manifest and resources to run the app's components in tests.
    testOptions.unitTests.isIncludeAndroidResources = true
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
}
