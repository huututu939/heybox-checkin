import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.heybox.checkin"
    compileSdk = 37
    // Compose 1.13（BOM 2026.11）要求 minor 发布 37.1；
    // backdrop 2.0.2 又要求 37.2。缺平台包时 AGP 会自己下载。
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "com.heybox.checkin"
        minSdk = 26
        targetSdk = 36
        versionCode = 51
        versionName = "2.2.0"
    }

    // 发布签名：keystore.properties 不进仓库，换机器时把 keystore 与属性文件一起带走，
    // 否则群友覆盖安装会因签名不一致而失败。
    val keystoreProps = Properties().apply {
        val file = rootProject.file("keystore.properties")
        if (file.exists()) file.inputStream().use { load(it) }
    }

    signingConfigs {
        if (keystoreProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // R8 已在 v1.8.1 真机回归（登录 / 设备令牌 / 小组件 / 更新）后开启；
            // 以后新增反射或 JS 桥时，先补 keep 规则并在真机回归登录与小组件再发版。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keystoreProps.getProperty("storeFile") != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    // AGP 9 在 Windows 上跑 lintVital 会锁住 lint-cache 里的 jar 导致 release 构建失败；
    // 这里关掉发版前的 lint 检查（CI 仍然跑单测 + debug 构建）。
    lint {
        checkReleaseBuilds = false
        // lintDebug 在 CI 里跑；有 Error 就失败，Warning 不影响出包
        abortOnError = true
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("io.github.kyant0:backdrop:2.0.2")
    implementation("io.github.kyant0:shapes:1.2.1")
    // 只用 core 里的 QR 编码部分给 B 站扫码登录画码；R8 会把没用到的类削掉
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20260814")
}
