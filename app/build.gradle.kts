import java.util.Properties

// 버전은 저장소 최상단 version.properties 의 VERSION_NAME(주.부.수 = aa.bb.cc) 하나로 관리합니다.
val versionProps = Properties().apply { rootProject.file("version.properties").inputStream().use { load(it) } }
val appVersionName: String = versionProps.getProperty("VERSION_NAME").trim()
val (vMajor, vMinor, vPatch) = appVersionName.split(".").map { it.toInt() }
val appVersionCode = vMajor * 10000 + vMinor * 100 + vPatch

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.daitday.subwayalarm"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.daitday.subwayalarm"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName

        // 🚌 버스 인증키(공공데이터포털): 저장소에는 넣지 않고, 빌드할 때만 넣습니다.
        //  - GitHub Actions: 저장소 Settings → Secrets → BUS_KEY_SEOUL / BUS_KEY_GYEONGGI (경기는 비우면 서울 키 사용)
        //  - 내 컴퓨터 빌드: local.properties 에 busKeySeoul=..., busKeyGyeonggi=... (git 에 안 올라감)
        val localProps = Properties().apply {
            rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
        }
        fun secret(env: String, local: String): String =
            (System.getenv(env)?.takeIf { it.isNotBlank() } ?: localProps.getProperty(local) ?: "").trim()
                .replace("\\", "\\\\").replace("\"", "\\\"")
        buildConfigField("String", "BUS_KEY_SEOUL", "\"${secret("BUS_KEY_SEOUL", "busKeySeoul")}\"")
        buildConfigField("String", "BUS_KEY_GYEONGGI", "\"${secret("BUS_KEY_GYEONGGI", "busKeyGyeonggi")}\"")
    }

    // 모든 빌드를 같은 키로 서명해야 휴대폰에서 '업데이트'로 설치됩니다.
    signingConfigs {
        create("shared") {
            storeFile = rootProject.file("keystore/subway-alarm.jks")
            storePassword = "subwayalarm"
            keyAlias = "subwayalarm"
            keyPassword = "subwayalarm"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("shared")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("shared")
        }
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all { it.testLogging { events("passed", "failed"); showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL } }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")

    implementation("com.google.android.gms:play-services-location:21.3.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")

    // 전체 구동 시뮬레이션 (src/test, CI의 sim 워크플로에서 실행)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
}
