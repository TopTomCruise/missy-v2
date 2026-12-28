import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.sqldelight)
}

// 本機設定只走 local.properties（已在 .gitignore）；金鑰與 client id 不進版控。
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) file.inputStream().use(::load)
}

fun localProperty(name: String, fallback: String): String = localProperties.getProperty(name) ?: fallback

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
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Google Web client ID（公開識別碼，不是密鑰）：後端用它驗 aud，App 用它當 serverClientId。
        // 可用 local.properties 的 missy.googleWebClientId 覆寫。
        buildConfigField(
            "String",
            "GOOGLE_WEB_CLIENT_ID",
            "\"${localProperty("missy.googleWebClientId", "842293394255-1rgf82kvvq5drijj0g3ju3uunk99eoqc.apps.googleusercontent.com")}\"",
        )
        // 票 #487：FCM 無內容門鈴。憑據只從 local.properties 讀，不進版控；留空就停用推播（不影響其他功能）。
        buildConfigField("String", "FIREBASE_APPLICATION_ID", "\"${localProperty("missy.firebaseApplicationId", "")}\"")
        buildConfigField("String", "FIREBASE_API_KEY", "\"${localProperty("missy.firebaseApiKey", "")}\"")
        buildConfigField("String", "FIREBASE_PROJECT_ID", "\"${localProperty("missy.firebaseProjectId", "")}\"")
        buildConfigField("String", "FIREBASE_SENDER_ID", "\"${localProperty("missy.firebaseSenderId", "")}\"")
    }

    buildTypes {
        debug {
            buildConfigField("String", "CLOUD_BASE_URL", "\"${localProperty("missy.cloudBaseUrl", "http://localhost:8787")}\"")
            // Debug keeps x86_64 for the API 35 emulator and arm64-v8a for devices.
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        }
        release {
            isMinifyEnabled = false
            buildConfigField("String", "CLOUD_BASE_URL", "\"${localProperty("missy.cloudBaseUrlRelease", "https://missy-cloud-staging.shared-fund-line-bot.workers.dev")}\"")
            // Release ships only arm64-v8a (Pixel 7); no 32-bit or x86 native libraries.
            ndk { abiFilters += listOf("arm64-v8a") }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            // Compose UI tests run on Robolectric, which needs the merged resources/manifest.
            isIncludeAndroidResources = true
        }
    }

    sourceSets["main"].java.srcDir(rootProject.file("../contract/gen/kotlin"))

    // Same as V0: keep native libraries and dex compressed so the downloadable APK stays under the
    // 100 MiB distribution limit; extraction/loading is verified by the emulator instrumentation run.
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        dex {
            useLegacyPackaging = true
        }
    }

    lint {
        abortOnError = true
        checkDependencies = false
        htmlReport = true
        xmlReport = true
    }
}

sqldelight {
    databases {
        // 選 SQLDelight 而非 Room：資料層的 JVM 單元測試要能直接開記憶體 SQLite，
        // Room 得靠 Robolectric 才跑得起來；SQLDelight 有純 JVM driver，同一份 schema 兩邊跑。
        create("MissyDatabase") {
            packageName.set("com.toptomcruise.missy.v2.data.db")
        }
    }
}

kotlin {
    jvmToolchain(17)
    compilerOptions {
        // jqwik 靠型別註解限定隨機範圍；少了這個，List<@IntRange Int> 會產生任意整數，操作全部空轉。
        freeCompilerArgs.add("-Xemit-jvm-type-annotations")
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.activity.compose)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    lintChecks(project(":lint-rules"))

    implementation(libs.protobuf.java)
    implementation(libs.protobuf.kotlin)
    implementation(libs.protobuf.java.util)
    implementation(libs.okhttp)
    implementation(libs.coroutines.android)
    implementation(libs.work.runtime)
    implementation(libs.credentials)
    implementation(libs.credentials.play.services)
    implementation(libs.googleid)
    implementation(libs.play.services.auth)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)
    implementation(libs.security.crypto)
    implementation(libs.sqldelight.runtime)
    implementation(libs.sqldelight.android.driver)
    implementation(libs.sqldelight.coroutines)
    implementation(libs.onnxruntime.android)
    implementation(libs.opencv.android)

    testImplementation(libs.kotlin.test)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.junit4)
    testRuntimeOnly(libs.junit.vintage)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.sqldelight.sqlite.driver)
    testImplementation(libs.jqwik)
    testImplementation(libs.org.json)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.junit)
    // 測試裡的 WorkManager 要用官方初始化（SynchronousExecutor）：真的佇列，但不靠背景執行緒。
    testImplementation(libs.work.testing)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testRuntimeOnly(libs.junit.platform.launcher)

    androidTestImplementation(libs.junit4)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
}

val designSpec = rootProject.layout.projectDirectory.file("../DESIGN.md")
val aiCapabilities = rootProject.layout.projectDirectory.file("../contract/ai-capabilities.json")
val progressCatalog = rootProject.layout.projectDirectory.file("../contract/deal-progress-catalog.json")

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // Token tests read DESIGN.md §3 directly, so a spec edit re-runs them instead of hitting the cache.
    inputs.file(designSpec).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("missy.designSpec", designSpec.asFile.absolutePath)
    // 人機能力對照表（票 #282）：只改表也要讓掃描測試重跑，不能吃到舊的 UP-TO-DATE。
    inputs.file(aiCapabilities).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("missy.aiCapabilities", aiCapabilities.asFile.absolutePath)
    // 推進清單（票 #413）：手機的固定清單要和契約那一份一樣。
    inputs.file(progressCatalog).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("missy.progressCatalog", progressCatalog.asFile.absolutePath)
    // Contract vectors are language neutral; the Android replay reads the same files cloud/vitest reads.
    inputs.dir(rootProject.layout.projectDirectory.dir("../contract/vectors")).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("missy.contractVectors", rootProject.layout.projectDirectory.dir("../contract/vectors").asFile.absolutePath)
    // 跨端整合測試預設略過；明確給了本機 Worker 位址才跑（見 LocalCloudIntegrationTest）。
    providers.systemProperty("missy.localCloudUrl").orNull?.let { systemProperty("missy.localCloudUrl", it) }
    providers.environmentVariable("MISSY_LOCAL_CLOUD_URL").orNull?.let { environment("MISSY_LOCAL_CLOUD_URL", it) }
    // Test 的 environment／systemProperty 不算 Gradle 的輸入：位址換了（或從有到沒有）要自己說，
    // 否則會沿用上一次的成績單，那 6 例看起來跑過、其實這次沒跑（票 #48）。
    inputs.property(
        "missy.localCloudUrl",
        providers.systemProperty("missy.localCloudUrl").orNull
            ?: providers.environmentVariable("MISSY_LOCAL_CLOUD_URL").orNull
            ?: "",
    )
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

tasks.named("check") {
    dependsOn(":lint-rules:test")
}
