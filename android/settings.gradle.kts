pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "missy-v2"

include(":app")
// Android Lint checks that enforce DESIGN.md on :app (UAST-resolved, so import aliases cannot dodge them).
include(":lint-rules")
