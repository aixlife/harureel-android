plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "ai.aixlife.harureel"
    compileSdk = 36
    defaultConfig {
        applicationId = "ai.aixlife.harureel"
        minSdk = 33
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        // 갤럭시 등 요즘 폰은 모두 arm64 라서 설치 파일 크기를 줄이려고 arm64 만 넣는다
        ndk { abiFilters += "arm64-v8a" }
    }
    // 서명은 선택 사항이다. 환경변수를 주면 그 키로 release 를 서명하고, 없으면 서명 안 된 release 가 나온다.
    // 키 파일과 비밀번호는 저장소에 넣지 않는다.
    //   HARUREEL_KEYSTORE=/path/to/release.jks HARUREEL_KEYSTORE_PASSWORD=... ./gradlew assembleRelease
    val keystorePath = System.getenv("HARUREEL_KEYSTORE")
    signingConfigs {
        if (keystorePath != null) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("HARUREEL_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("HARUREEL_KEY_ALIAS") ?: "harureel"
                keyPassword = System.getenv("HARUREEL_KEY_PASSWORD") ?: System.getenv("HARUREEL_KEYSTORE_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            if (keystorePath != null) signingConfig = signingConfigs.getByName("release")
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    androidResources { noCompress += "mp3" }
}

kotlin { jvmToolchain(17) }

dependencies {
    val bom = platform("androidx.compose:compose-bom:2025.09.01")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.media3:media3-transformer:1.8.0")
    implementation("androidx.media3:media3-effect:1.8.0")
    implementation("androidx.media3:media3-common:1.8.0")
    implementation("com.google.mlkit:image-labeling:17.0.9")
}
