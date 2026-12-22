import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 签名信息放在 keystore.properties（不提交到仓库），写法见 keystore.properties.example
val signing = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.reader()?.use { load(it) }
}

android {
    namespace = "com.cheji.askai"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.cheji.askai"
        minSdk = 26
        // DiLink 3 车机要求 targetSdk 不高于 33
        targetSdk = 33
        versionCode = 3
        versionName = "2.0"
    }

    signingConfigs {
        if (!signing.isEmpty) create("self") {
            storeFile = rootProject.file(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // 没有配置自己的证书时用调试证书，保证拿到源码就能编译安装
            signingConfig = signingConfigs.findByName("self") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // 唯一的第三方依赖：WebSocket 客户端
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // 只用于电脑上跑单元测试，不会打进 APK
    testImplementation("junit:junit:4.13.2")
}
