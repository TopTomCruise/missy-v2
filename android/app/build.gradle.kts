plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.toptomcruise.missy.v2"
    compileSdk = 36

    defaultConfig {
        // android/AGENTS.md §3: V2 ships side by side with v0 under its own package.
        applicationId = "com.toptomcruise.missy.v2"
        minSdk = 35
        targetSdk = 36
        versionCode = 1
        versionName = "0.0.1"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    lint {
        abortOnError = true
        checkDependencies = false
        htmlReport = true
        xmlReport = true
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.kotlin.test)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

val designSpec = rootProject.layout.projectDirectory.file("../DESIGN.md")

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // Token tests read DESIGN.md §3 directly, so a spec edit re-runs them instead of hitting the cache.
    inputs.file(designSpec).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("missy.designSpec", designSpec.asFile.absolutePath)
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

tasks.named("check") {
    dependsOn(rootProject.tasks.named("checkRules"), rootProject.tasks.named("checkRulesFixtures"))
}
