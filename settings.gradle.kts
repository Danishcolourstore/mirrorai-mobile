pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "mirrorai-mobile"
include(":core")
// The Android app needs the Android SDK (sdk.dir in local.properties or ANDROID_HOME).
val localProps = file("local.properties")
val hasSdk = System.getenv("ANDROID_HOME") != null ||
    (localProps.exists() && localProps.readText().contains("sdk.dir"))
if (hasSdk) include(":app")
