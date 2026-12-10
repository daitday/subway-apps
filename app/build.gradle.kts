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

// 비밀값(서명 키·API 키·광고 ID)은 저장소에 넣지 않고 CI 비밀값(환경 변수)이나 로컬 local.properties 에서 읽습니다.
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun secret(name: String, default: String = ""): String =
    (System.getenv(name) ?: localProps.getProperty(name) ?: default).trim()

// 구글 공식 '테스트' 광고 ID (실제 ID를 비밀값으로 넣기 전까지 테스트 광고만 나옴)
val testAdmobAppId = "ca-app-pub-3940256099942544~3347511713"
val testAdmobBanner = "ca-app-pub-3940256099942544/9214589741"

android {
    namespace = "com.daitday.subwayalarm"
    compileSdk = 36

    defaultConfig {
        // Play 스토어용 앱 ID (한 번 올리면 바꿀 수 없음). GitHub 테스트용(debug)은 아래에서 예전 ID 유지
        applicationId = "com.daitday.jigaknono"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
        buildConfigField("String", "BUS_KEY_SEOUL", "\"${secret("BUS_KEY_SEOUL")}\"")
        buildConfigField("String", "BUS_KEY_GYEONGGI", "\"${secret("BUS_KEY_GYEONGGI")}\"")
        manifestPlaceholders["admobAppId"] = secret("ADMOB_APP_ID", testAdmobAppId).ifEmpty { testAdmobAppId }
        buildConfigField("String", "ADMOB_BANNER_ID", "\"${secret("ADMOB_BANNER_ID", testAdmobBanner).ifEmpty { testAdmobBanner }}\"")
    }

    signingConfigs {
        // GitHub 릴리스(직접 설치)용: 모든 빌드를 같은 키로 서명해야 '업데이트'로 설치됩니다.
        create("shared") {
            storeFile = rootProject.file("keystore/subway-alarm.jks")
            storePassword = "subwayalarm"
            keyAlias = "subwayalarm"
            keyPassword = "subwayalarm"
        }
        // Play 스토어 업로드용: 비공개 업로드 키 (CI 비밀값 UPLOAD_KEYSTORE_BASE64 → upload.jks)
        val uploadStore = secret("UPLOAD_KEYSTORE_FILE", rootProject.file("upload.jks").path)
        if (rootProject.file(uploadStore).exists() && secret("UPLOAD_KEYSTORE_PASSWORD").isNotEmpty()) {
            create("upload") {
                storeFile = rootProject.file(uploadStore)
                storePassword = secret("UPLOAD_KEYSTORE_PASSWORD")
                keyAlias = secret("UPLOAD_KEY_ALIAS", "upload")
                keyPassword = secret("UPLOAD_KEY_PASSWORD", secret("UPLOAD_KEYSTORE_PASSWORD"))
            }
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
            // -PtestSign: 출시 버전을 휴대폰에 직접 설치해 보기 위한 확인용 APK (공용 키로 서명, 설정은 출시와 동일)
            signingConfig = if (project.hasProperty("testSign")) signingConfigs.getByName("shared") else signingConfigs.findByName("upload")
        }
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

// GitHub 릴리스로 직접 설치하던 앱이 계속 '업데이트'되도록 debug 빌드는 예전 앱 ID 유지
androidComponents {
    onVariants(selector().withBuildType("debug")) { variant ->
        variant.applicationId.set("com.daitday.subwayalarm")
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

    // 광고 (메인 화면 아래 배너만) + 광고 동의(UMP)
    implementation("com.google.android.gms:play-services-ads:24.4.0")
    implementation("com.google.android.ump:user-messaging-platform:3.2.0")
}
