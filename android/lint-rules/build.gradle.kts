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

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // Each issue's red/green fixtures live in android/rule-fixtures/<IssueId>/{violation,allowed}/.
    inputs.dir(ruleFixtures).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("missy.ruleFixtures", ruleFixtures.asFile.absolutePath)
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
