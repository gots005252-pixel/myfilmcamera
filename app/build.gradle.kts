plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.myfilmcamera"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.myfilmcamera"
        minSdk = 33          // Pixel 9a 前提。10bit出力やDynamicRangeProfilesを素直に使える
        targetSdk = 36
        versionCode = 240
        versionName = "0.140.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Pixel 9a（arm64）だけ。ARCore のほかの ABI のネイティブライブラリを入れない
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    // デバッグ署名の鍵を固定する（CIで毎回新しい鍵になると、上書きインストールできないため）。
    // 公開しても問題のない、標準のデバッグ鍵と同じ形式の鍵。リリース用には使わない。
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    // 配布するのはリリース版：R8で縮めてAPKを小さくする（デバッグ版の約1/5）。
    // 署名はデバッグ版と同じ鍵なので、これまでの版に上書きインストールできる
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    // ライブラリの他言語の文字列を入れない（v0.61.0：古い resourceConfigurations から置き換え）
    androidResources {
        localeFilters += listOf("ja", "en")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // APKに依存関係の一覧（署名ブロック）を入れない
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    // リリースビルドの lint で止めない（CIは単体テストで確認する）
    lint {
        checkReleaseBuilds = false
    }
}

kotlin {
    jvmToolchain(17)
}

// 単体テストで OpenCV を動かす：PC 用の .so だけを取り出す（APK には入らない。クラスは org.opencv:opencv の物を使う）
val cvNative: Configuration by configurations.creating { isTransitive = false }
val cvLib = tasks.register<Copy>("cvLib") {
    from({ zipTree(cvNative.singleFile) }) { include("nu/pattern/opencv/linux/x86_64/*.so"); eachFile { path = "libopencv_java4.so" } }
    into(layout.buildDirectory.dir("cvlib")); includeEmptyDirs = false
}
tasks.withType<Test>().configureEach { dependsOn(cvLib); systemProperty("java.library.path", layout.buildDirectory.dir("cvlib").get().asFile.path) }

dependencies {
    cvNative("org.openpnp:opencv:4.9.0-0")
    val composeBom = platform("androidx.compose:compose-bom:2025.06.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.1")
    implementation("androidx.exifinterface:exifinterface:1.4.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // QRコード・バーコードの読み取り：主に ML Kit（Play 開発者サービスの部品を使う版。アプリは大きくならない）、
    // 使えない端末では ZXing（端末内で完結）
    implementation("com.google.android.gms:play-services-mlkit-barcode-scanning:18.3.1")
    implementation("com.google.zxing:core:3.5.3")
    // 3D スキャン：位置・向き（VIO）と深度。Play 開発者サービス for AR を使う（任意）
    implementation("com.google.ar:core:1.50.0")
    // 3D スキャン：撮影中の検出と仕上げ（arm64 のみ）。入口は scan3d/ScanCv.kt
    implementation("org.opencv:opencv:4.10.0")

    testImplementation("junit:junit:4.13.2")
}
