// A throwaway test app for phone-to-phone NFC (Host Card Emulation + reader mode), kept out of the main build.
// Build from the repo root: ./gradlew -p experiments/nfc-test installDebug
pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
    // The main app's versions, so this builds with the same plugins and libraries.
    versionCatalogs { create("libs") { from(files("../../gradle/libs.versions.toml")) } }
}
rootProject.name = "nfc-test"
