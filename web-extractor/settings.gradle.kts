pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

// The name becomes the webpack library name, so the generated bundle exposes its
// @JsExport functions as window.wx (search, stream).
rootProject.name = "wx"
