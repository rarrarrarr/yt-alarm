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
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
