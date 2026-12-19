import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// AI 번역 ZIP: 사진을 골라 번역용 ZIP(지시서 포함) 하나 만들기
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val ciVersionCode = System.getenv("VERSION_CODE")?.toIntOrNull() ?: 1
val ciVersionName = System.getenv("VERSION_NAME") ?: "0.1.0-dev"

android {
    namespace = "io.github.aitranslatezip"
    compileSdk = 35

    defaultConfig {
        // 바꾸지 말 것 (업데이트 설치가 안 됨)
        applicationId = "io.github.aitranslatezip"
        minSdk = 29
        targetSdk = 35
        versionCode = ciVersionCode
        versionName = ciVersionName
    }

    // 서명 키는 저장소에 두지 않는다. CI 가 GitHub Secrets(SIGNING_KEYSTORE_B64, SIGNING_PASSWORD)에서
    // 키 파일을 풀어 SIGNING_KEYSTORE 경로로 넘긴다. 키가 없으면(내 컴퓨터 빌드) 기본 디버그 키로 서명.
    val ksPath = System.getenv("SIGNING_KEYSTORE")
    signingConfigs {
        if (ksPath != null) create("release") {
            // 바꾸지 말 것 (서명이 다르면 업데이트 설치가 안 됨)
            storeFile = file(ksPath)
            storePassword = System.getenv("SIGNING_PASSWORD")
            keyAlias = "aitz"
            keyPassword = System.getenv("SIGNING_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (ksPath != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    packaging {
        resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/9/OSGI-INF/MANIFEST.MF")
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.kotlinx.coroutines.android)
}
