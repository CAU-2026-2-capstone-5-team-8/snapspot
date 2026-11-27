import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun key(name: String, default: String = ""): String =
    "\"" + (localProps.getProperty(name) ?: System.getenv(name) ?: default) + "\""

android {
    namespace = "com.capstone.snapspot"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.capstone.snapspot"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.2.0"
        // GEMINI_GATEWAY=baze in local.properties: screenshot reads and taste embeddings go through the school's BAZE
        // gateway with BAZE_API_KEY (same Gemini models, billed to the school) instead of Google with GEMINI_API_KEY.
        // The key ends up in the APK either way: build such an APK only for the team's own phones.
        val viaBaze = localProps.getProperty("GEMINI_GATEWAY") == "baze"
        // -PnoGemini: build without the Gemini key (device tests that must not spend Gemini quota).
        buildConfigField(
            "String", "GEMINI_API_KEY",
            if (project.hasProperty("noGemini")) "\"\"" else key(if (viaBaze) "BAZE_API_KEY" else "GEMINI_API_KEY"),
        )
        buildConfigField(
            "String", "GEMINI_BASE",
            if (viaBaze) "\"https://api.baze.co/v1/gateway/gemini/v1beta\"" else "\"https://generativelanguage.googleapis.com/v1beta\"",
        )
        buildConfigField("String", "GEMINI_EMBED_URL", if (viaBaze) "\"https://api.baze.co/v1/gateway/embeddings\"" else "\"\"")
        buildConfigField("String", "GEMINI_MODEL", key("GEMINI_MODEL", "gemini-3.5-flash-lite"))
        buildConfigField("String", "KAKAO_REST_KEY", key("KAKAO_REST_KEY"))
        buildConfigField("String", "KAKAO_NATIVE_KEY", key("KAKAO_NATIVE_KEY"))
        buildConfigField("String", "TMAP_APP_KEY", key("TMAP_APP_KEY"))
        // Kakao Map ships ARM libraries only; x86_64 emulators run them through ARM translation.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            it.useJUnitPlatform()
            // ./gradlew :app:testDebugUnitTest -Psim [-PsimWrite]: refresh radius experiment + real-Seoul check (docs/alerts/refresh-radius.md).
            if (project.hasProperty("sim")) {
                it.filter.includeTestsMatching("*UniformBranches*")
                it.systemProperty("sim.run", "true")
                it.systemProperty("sim.write", project.hasProperty("simWrite").toString())
                it.systemProperty("sim.out", rootProject.file("docs/alerts/refresh-radius.md").absolutePath)
                it.testLogging.showStandardStreams = true
                it.outputs.upToDateWhen { false }
            }
            // ./gradlew :app:testDebugUnitTest -PsimFetch: refresh the simulation's real Seoul data from Kakao.
            if (project.hasProperty("simFetch")) {
                it.filter.includeTestsMatching("*FetchSimData*")
                it.systemProperty("sim.fetch", "true")
                it.systemProperty("sim.kakaoKey", localProps.getProperty("KAKAO_REST_KEY") ?: System.getenv("KAKAO_REST_KEY") ?: "")
                it.systemProperty("sim.dataOut", project.file("src/test/resources/sim/seoul.json").absolutePath)
                it.testLogging.showStandardStreams = true
                it.outputs.upToDateWhen { false }
            }
            // ./gradlew :app:testDebugUnitTest -PredactBench [-PredactWrite]: redaction rate on synthetic screenshots (docs/privacy/redaction.md).
            if (project.hasProperty("redactBench")) {
                it.filter.includeTestsMatching("*RedactBench*")
                it.systemProperty("redact.run", "true")
                it.systemProperty("redact.write", project.hasProperty("redactWrite").toString())
                it.systemProperty("redact.out", rootProject.file("docs/privacy/redaction.md").absolutePath)
                it.testLogging.showStandardStreams = true
                it.outputs.upToDateWhen { false }
            }
            // ./gradlew :app:testDebugUnitTest -PtasteBench [-PtasteWrite]: taste recommendation accuracy, real Gemini embeddings (docs/recommend/taste.md).
            if (project.hasProperty("tasteBench")) {
                it.filter.includeTestsMatching("*TasteBench*")
                it.systemProperty("taste.run", "true")
                it.systemProperty("taste.write", project.hasProperty("tasteWrite").toString())
                it.systemProperty("taste.out", rootProject.file("docs/recommend/taste.md").absolutePath)
                it.systemProperty("taste.key", localProps.getProperty("GEMINI_API_KEY") ?: System.getenv("GEMINI_API_KEY") ?: "")
                it.testLogging.showStandardStreams = true
                it.outputs.upToDateWhen { false }
            }
            // ./gradlew :app:testDebugUnitTest -PtasteFigures: README figures for taste suggestions (SVG files in docs/taste).
            if (project.hasProperty("tasteFigures")) {
                it.filter.includeTestsMatching("*TasteFigures*")
                it.systemProperty("taste.figures.run", "true")
                it.systemProperty("taste.figures.out", rootProject.file("docs/taste").absolutePath)
                it.systemProperty("taste.kinds.table", project.file("src/main/resources/taste-kinds.tsv").absolutePath)
                it.testLogging.showStandardStreams = true
                it.outputs.upToDateWhen { false }
            }
            // ./gradlew :app:testDebugUnitTest -PtasteKinds [-PtasteKindsWrite]: kind similarity table for taste (app/src/main/resources/taste-kinds.tsv).
            if (project.hasProperty("tasteKinds")) {
                it.filter.includeTestsMatching("*TasteKinds*")
                it.systemProperty("taste.kinds.run", "true")
                it.systemProperty("taste.kinds.write", project.hasProperty("tasteKindsWrite").toString())
                it.systemProperty("taste.kinds.out", project.file("src/main/resources/taste-kinds.tsv").absolutePath)
                it.systemProperty("taste.key", localProps.getProperty("GEMINI_API_KEY") ?: System.getenv("GEMINI_API_KEY") ?: "")
                it.systemProperty("taste.kakao", localProps.getProperty("KAKAO_REST_KEY") ?: System.getenv("KAKAO_REST_KEY") ?: "")
                it.testLogging.showStandardStreams = true
                it.outputs.upToDateWhen { false }
            }
            // ./gradlew :app:testDebugUnitTest -PtasteLive [-PtasteLiveWrite | -PtasteLiveOffline] [-PtasteJudge=nvidia]: taste suggestions against real Kakao and Gemini (docs/recommend/taste-live.md).
            if (project.hasProperty("tasteLive")) {
                it.filter.includeTestsMatching("*TasteLive*")
                it.systemProperty("taste.live.run", "true")
                it.systemProperty("taste.live.write", project.hasProperty("tasteLiveWrite").toString())
                it.systemProperty("taste.live.out", rootProject.file("docs/recommend/taste-live.md").absolutePath)
                it.systemProperty("taste.human", rootProject.file("docs/recommend/taste-human.tsv").absolutePath)
                it.systemProperty("taste.key", localProps.getProperty("GEMINI_API_KEY") ?: System.getenv("GEMINI_API_KEY") ?: "")
                it.systemProperty("taste.kakao", localProps.getProperty("KAKAO_REST_KEY") ?: System.getenv("KAKAO_REST_KEY") ?: "")
                it.systemProperty("taste.judge.model", localProps.getProperty("GEMINI_JUDGE_MODEL") ?: "")
                // -PtasteJudge=nvidia: an open model on NVIDIA's free API judges (NVIDIA_API_KEY, NVIDIA_JUDGE_MODEL); writes docs/recommend/taste-live-nvidia.md.
                it.systemProperty("taste.judge", project.findProperty("tasteJudge")?.toString() ?: "gemini")
                it.systemProperty("taste.nvidia.key", localProps.getProperty("NVIDIA_API_KEY") ?: System.getenv("NVIDIA_API_KEY") ?: "")
                it.systemProperty("taste.nvidia.model", localProps.getProperty("NVIDIA_JUDGE_MODEL") ?: "")
                it.systemProperty("taste.file.model", project.findProperty("tasteFileModel")?.toString() ?: "")
                // -PtasteJudge=baze -PtasteJudgeModel=<id>: the school's BAZE gateway judges (BAZE_API_KEY env); writes taste-live-baze-<id>.md.
                it.systemProperty("taste.baze.key", System.getenv("BAZE_API_KEY") ?: "")
                it.systemProperty("taste.baze.model", project.findProperty("tasteJudgeModel")?.toString() ?: "")
                // -PtasteTeamOut=<file>: app and nearest picks as JSON for the teammate test page.
                it.systemProperty("taste.team.out", project.findProperty("tasteTeamOut")?.toString() ?: "")
                // -PtasteLiveOffline: no Gemini calls (rule and human sheet only). Gemini answers are cached in build/sim-cache.
                it.systemProperty("taste.live.gemini", (!project.hasProperty("tasteLiveOffline")).toString())
                it.systemProperty("sim.cache", layout.buildDirectory.dir("sim-cache").get().asFile.absolutePath)
                // -PtasteKindsDir=<dir>: a folder holding another taste-kinds.tsv, found before the app's own (docs/recommend/kinds-open/).
                // Stops when the file is missing, so a wrong path never measures the app's own table under another name.
                project.findProperty("tasteKindsDir")?.let { dir ->
                    val table = file("$dir/taste-kinds.tsv")
                    require(table.isFile) { "-PtasteKindsDir: no taste-kinds.tsv in $dir" }
                    it.classpath = files(dir) + it.classpath
                }
                it.testLogging.showStandardStreams = true
                it.outputs.upToDateWhen { false }
            }
            // ./gradlew :app:testDebugUnitTest -PwalkBench [-PwalkWrite]: straight-line vs walked course order on real Seoul places, TMAP pedestrian routes (docs/neighborhood/route-walk.md).
            if (project.hasProperty("walkBench")) {
                it.filter.includeTestsMatching("*WalkOrderBench*")
                it.systemProperty("walk.run", "true")
                it.systemProperty("walk.write", project.hasProperty("walkWrite").toString())
                it.systemProperty("walk.out", rootProject.file("docs/neighborhood/route-walk.md").absolutePath)
                it.systemProperty("walk.tmapKey", localProps.getProperty("TMAP_APP_KEY") ?: System.getenv("TMAP_APP_KEY") ?: "")
                // TMAP answers are cached in build/sim-cache; -PwalkMaxCalls caps one run's new calls (TMAP gives 1,000 a day free).
                it.systemProperty("walk.maxCalls", project.findProperty("walkMaxCalls")?.toString() ?: "320")
                it.systemProperty("sim.cache", layout.buildDirectory.dir("sim-cache").get().asFile.absolutePath)
                it.testLogging.showStandardStreams = true
                it.outputs.upToDateWhen { false }
            }
            // ./gradlew :app:testDebugUnitTest -ProuteBench [-ProuteWrite]: route algorithm benchmark (docs/neighborhood/route.md).
            if (project.hasProperty("routeBench")) {
                it.filter.includeTestsMatching("*RouteBench*")
                // Held-Karp at n = 20 keeps about 250MB of tables.
                it.maxHeapSize = "2g"
                it.systemProperty("route.run", "true")
                it.systemProperty("route.write", project.hasProperty("routeWrite").toString())
                it.systemProperty("route.out", rootProject.file("docs/neighborhood/route.md").absolutePath)
                it.testLogging.showStandardStreams = true
                it.outputs.upToDateWhen { false }
            }
        }
    }
}

kotlin {
    jvmToolchain(21)
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.work)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.play.location)
    implementation(libs.okhttp)
    implementation(libs.serialization.json)
    implementation(libs.coroutines.android)
    implementation(libs.coroutines.play)
    implementation(libs.kakao.map)
    // On-device reading before anything goes to Gemini (image/ShotReader.kt).
    implementation(libs.mlkit.text.korean)
    implementation(libs.mlkit.barcode)
    implementation(libs.glance.appwidget)
    // Draws the QR code places are shared with (core/QrMatrix.kt); reading codes stays with ML Kit.
    implementation(libs.zxing.core)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
