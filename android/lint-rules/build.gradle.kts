import java.util.Properties

plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    compileOnly(libs.lint.api)
    compileOnly(libs.lint.checks)

    testImplementation(libs.lint.api)
    testImplementation(libs.lint.checks)
    testImplementation(libs.lint.tests)
    testImplementation(libs.kotlin.test)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    manifest {
        attributes("Lint-Registry-v2" to "com.toptomcruise.missy.v2.lint.MissyIssueRegistry")
    }
}

val ruleFixtures = rootProject.layout.projectDirectory.dir("rule-fixtures")

/**
 * lint 的測試要靠 Android SDK 解析資源；沒有 SDK 時 `TestLintTask` 會靜默少解析，detector 跟著少報，
 * 訊息變成「reported lines differ」而看不出是環境問題。Gradle 已知的位置優先：`local.properties` 的
 * `sdk.dir`，其次 `ANDROID_HOME`／`ANDROID_SDK_ROOT`；都沒有就在測試開始前一句話講清楚。
 */
val androidSdkDir: String? = run {
    val fromLocalProperties = rootProject.file("local.properties")
        .takeIf { it.isFile }
        ?.let { file -> Properties().apply { file.reader().use { load(it) } }.getProperty("sdk.dir") }
        ?.takeIf { it.isNotBlank() }
    fromLocalProperties
        ?: providers.environmentVariable("ANDROID_HOME").orNull?.takeIf { it.isNotBlank() }
        ?: providers.environmentVariable("ANDROID_SDK_ROOT").orNull?.takeIf { it.isNotBlank() }
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    val sdkDir = androidSdkDir
    doFirst {
        if (sdkDir == null || !File(sdkDir).isDirectory) {
            throw GradleException("找不到 Android SDK，請設 ANDROID_HOME 或 local.properties 的 sdk.dir")
        }
    }
    systemProperty("missy.androidSdkDir", sdkDir ?: "")
    // Each issue's red/green fixtures live in android/rule-fixtures/<IssueId>/{violation,allowed}/.
    inputs.dir(ruleFixtures).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("missy.ruleFixtures", ruleFixtures.asFile.absolutePath)
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
