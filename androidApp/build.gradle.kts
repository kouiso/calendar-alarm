import org.gradle.api.tasks.testing.logging.TestExceptionFormat

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// google-services.json は Git に入れない (.gitignore)。配布 (fad.yml) は secret から戻してから組み、
// 戻せなければ配布を止める。PR の CI・手元・クラウドのビルドにはこのファイルが無く、
// google-services plugin はファイルが無いとビルドを落とすため、ある時だけ Firebase の plugin を掛ける。
// ファイルが無いビルドでは Firebase が初期化されず、Crashlytics へは何も送られない
if (file("google-services.json").exists()) {
    apply(plugin = libs.plugins.google.services.get().pluginId)
    apply(plugin = libs.plugins.firebase.crashlytics.get().pluginId)
}

// WHY: com.calendaralarm は Google Play で他者が使用済みのため、ストアへ出す release だけ別の ID にする。
// debug (FAD で配る版) と e2eMinified は、入っている端末と E2E のスクリプトのため com.calendaralarm のまま
androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        variant.applicationId.set("com.app.calendar_alarm")
    }
}

android {
    namespace = "com.calendaralarm"
    compileSdk {
        version = release(libs.versions.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.compileSdkMinor.get().toInt()
        }
    }

    defaultConfig {
        applicationId = "com.calendaralarm"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        // 配布のたびに上がる番号 (#309)。配布の workflow が -PversionCode=<run_number> で渡す。
        // 渡さない手元のビルドは 1。数でない・1 未満の値はビルドを止める (黙って 1 に戻すと番号が下がるため)
        versionCode = providers.gradleProperty("versionCode").orNull?.let { raw ->
            raw.toIntOrNull()?.takeIf { it >= 1 }
                ?: throw GradleException("versionCode must be a positive integer: $raw")
        } ?: 1
        // 利用者に見える版 (#453)。配布は -PversionName=<版> で渡す。空白なら既定に戻る
        versionName = providers.gradleProperty("versionName").orNull?.takeIf { it.isNotBlank() } ?: "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // AI のキーは利用者に入力させず、ビルドする側が渡す (局長決定 2026-10-17 で入力欄を廃止)。
        // 渡さないビルドでは AI の入口を出さない
        val openRouterKey = providers.gradleProperty("openrouterApiKey")
            .orElse(providers.environmentVariable("OPENROUTER_API_KEY"))
            .getOrElse("")
        buildConfigField("String", "OPENROUTER_API_KEY", "\"${openRouterKey.replace("\"", "")}\"")
        // AI の鍵が無いビルドでは印刷サービス（メールから予定の受け口）を無効にする (#452 子 C)。
        // 鍵が無いと PDF を予定に変換できず行き止まりになるため、サービスごと出さない
        resValue("bool", "mail_print_service_enabled", openRouterKey.isNotBlank().toString())
    }

    // Play へ出す版の署名 (#453)。4つの環境変数がそろった時だけ入れる。
    // 手元や PR の CI では無いので署名なしで作れる。一部だけあると気づかず署名なしになるのを防ぐため止める
    signingConfigs {
        create("upload") {
            val storeFileValue = providers.environmentVariable("ANDROID_UPLOAD_KEYSTORE_FILE").orNull
            val storePasswordValue = providers.environmentVariable("ANDROID_UPLOAD_KEYSTORE_PASSWORD").orNull
            val keyAliasValue = providers.environmentVariable("ANDROID_UPLOAD_KEY_ALIAS").orNull
            val keyPasswordValue = providers.environmentVariable("ANDROID_UPLOAD_KEY_PASSWORD").orNull
            val present = listOf(storeFileValue, storePasswordValue, keyAliasValue, keyPasswordValue).count { !it.isNullOrBlank() }
            if (present in 1..3) {
                throw GradleException("ANDROID_UPLOAD_* must be set together")
            }
            if (present == 4) {
                storeFile = file(storeFileValue!!)
                storePassword = storePasswordValue
                keyAlias = keyAliasValue
                keyPassword = keyPasswordValue
            }
        }
    }

    buildTypes {
        release {
            // 署名の4つがそろった時だけ upload 鍵で署名する (そろっていなければ署名なしのまま)
            if (signingConfigs.getByName("upload").storeFile != null) {
                signingConfig = signingConfigs.getByName("upload")
            }
            // R8 (縮小・難読化・最適化)。戻す時はこの 1 行を false にする (#220)
            isMinifyEnabled = true
            isShrinkResources = isMinifyEnabled
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // WHY: 配布物に入れた鍵は取り出せるので、渡されても空にする (#220)。AI を配る時は鍵をサーバー側に置く
            buildConfigField("String", "OPENROUTER_API_KEY", "\"\"")
            resValue("bool", "mail_print_service_enabled", "false")
        }
        // 停止 E2E 専用 (#220)。release と同じ R8 (縮小・難読化・最適化・リソース縮小) で作る。
        // debuggable な variant では R8 が debug モードで動き、名前が変わらない。そのため debuggable にせず、
        // release を初期値にして署名だけ debug 鍵にする (CI に release 鍵は無い。配布物にはならない)。
        // applicationId は変えない (E2E のスクリプトが com.calendaralarm を前提にするため)
        create("e2eMinified") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
        // AGP 9 で既定が false になった。defaultConfig の resValue（印刷サービスの有効・無効）に要る
        resValues = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                // WHY: Gradle の既定の 512MB では、Robolectric で画面を描く試験が増えて OutOfMemoryError になる
                it.maxHeapSize = "2g"
                // このマシンの egress は repo.maven.apache.org が 429 を返すため GCS ミラーへ
                it.systemProperty(
                    "robolectric.dependency.repo.url",
                    "https://maven-central.storage-download.googleapis.com/maven2",
                )
                it.systemProperty("robolectric.dependency.repo.id", "gcs-mirror")
                // 既定では失敗の行番号しか出ず、assert のメッセージ (期待と実測の値) が CI のログに残らない。
                // 失敗の理由を CI のログだけで読めるように、メッセージとスタックを全部出す
                it.testLogging {
                    events("failed")
                    exceptionFormat = TestExceptionFormat.FULL
                    showCauses = true
                }
            }
        }
    }

    // 今ある指摘は lint-baseline.xml に固定し、新しい指摘だけでビルドを落とす (#300)
    lint {
        baseline = file("lint-baseline.xml")
        // 日付と通信で結果が変わる「新しい版がある」系は切る。CI と手元で結果を揃えるため (#386)
        disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable")
        // WHY: 英語の端末に日本語が残る種類は、警告のままだと CI を通る (#386)
        error += setOf("SetTextI18n", "HardcodedText")
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
            // kotlinx-datetime 0.7 以降は Clock を標準ライブラリの kotlin.time.Clock に任せる。
            // kotlin.time の Clock・Instant は ExperimentalTime の印付きなので、モジュール全体で許す
            optIn.add("kotlin.time.ExperimentalTime")
        }
    }
}

dependencies {
    implementation(project(":shared"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.activity.compose)
    implementation(libs.navigation.compose)

    implementation(libs.core.ktx)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.work.runtime)
    implementation(libs.datastore.preferences)
    implementation(libs.ktor.client.cio)
    implementation(libs.glance.appwidget)
    implementation(libs.glance.material3)

    implementation(libs.kotlinx.datetime)
    implementation(libs.kotlinx.coroutines.android)
    // Googleカレンダー連携 (Calendar API の eventType 取得に必要)
    implementation("com.google.android.gms:play-services-auth:22.0.0")
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.pdfbox.android)
    // 落ちた時の stack trace を自動で集める。Analytics は入れない (breadcrumb が無くても集計と通知は動く)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.crashlytics)

    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlin.test)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
}
