import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("androidx.baselineprofile")
}

android {
    namespace = "com.heybox.checkin"
    compileSdk = 37
    // Compose 1.13（BOM 2026.11）要求 minor 发布 37.1；
    // backdrop 2.0.2 又要求 37.2。缺平台包时 AGP 会自己下载。
    compileSdkMinor = 2

    // QuickJS 脚本运行时（PoC / 接入骨架）用 NDK + CMake 从源码构建四 ABI 原生库。
    ndkVersion = "30.0.16248370"

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    defaultConfig {
        applicationId = "com.heybox.checkin"
        minSdk = 26
        targetSdk = 36
        versionCode = 81
        versionName = "2.15.0"
        // 预览数据只给 debug、benchmark 与 baseline profile 的免混淆构建；
        // release 单独强制关闭（见 buildTypes.release）。
        buildConfigField("boolean", "PREVIEW_ENABLED", "true")
        // UI 回归测试要能起真正的 Activity
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        externalNativeBuild {
            cmake {
                // C++ 运行时静态链接，不多带一个 libc++_shared.so。
                arguments += listOf("-DANDROID_STL=c++_static")
                cppFlags += listOf("-std=c++17")
            }
        }
        ndk {
            // QuickJS 四 ABI 会把 APK 撑到 +3.13MiB；砍掉几乎没有真机的 32 位 x86，
            // 保留 arm64 / armv7 真机与 x86_64 模拟器，增量约 +2.30MiB。
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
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
        debug {
            buildConfigField("boolean", "PREVIEW_ENABLED", "true")
        }
        release {
            // R8 已在 v1.8.1 真机回归（登录 / 设备令牌 / 小组件 / 更新）后开启；
            // 以后新增反射或 JS 桥时，先补 keep 规则并在真机回归登录与小组件再发版。
            isMinifyEnabled = true
            isShrinkResources = true
            buildConfigField("boolean", "PREVIEW_ENABLED", "false")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keystoreProps.getProperty("storeFile") != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        // Baseline Profile 采集用：与 release 同源，但允许用 debug 签名装到测试机；
        // 只有这个构建打开预览数据，release 依旧关闭。
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            matchingFallbacks += listOf("release")
            buildConfigField("boolean", "PREVIEW_ENABLED", "true")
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

baselineProfile {
    // 生成物落到源码目录，保证 CI / 其他机器构建 release 时也能带上 profile
    saveInSrc = true
}

/**
 * 发版前扫一遍占位符。
 *
 * 敏感值（邮箱、手机号、密钥）在会话里是掩码形态，写进文件后如果忘了替换，
 * 就会带着 `{{XXX_xxx}}` 发出去——用户看到的是一串看不懂的东西。
 * 扫描所有会随包分发或给用户看的文本；发现残留直接让发布构建失败。
 */
val checkPlaceholders by tasks.registering {
    group = "verification"
    description = "检查发布内容里有没有残留的占位符"
    val roots = listOf(
        file("src/main"),
        rootProject.file("README.md"),
        rootProject.file("THIRD_PARTY_NOTICES.md"),
        rootProject.file("docs"),
    )
    doLast {
        val pattern = Regex("\\{\\{[A-Z][A-Z0-9_]*_[a-z0-9]+\\}\\}")
        val textExtensions = setOf("kt", "xml", "txt", "md", "json")
        val files = buildList {
            roots.forEach { root ->
                if (root.isFile) {
                    add(root)
                } else if (root.exists()) {
                    addAll(
                        root.walkTopDown().filter {
                            it.isFile && it.extension.lowercase() in textExtensions
                        },
                    )
                }
            }
        }
        val hits = files.mapNotNull { file ->
            val found = pattern.findAll(file.readText()).map { it.value }.distinct().toList()
            if (found.isEmpty()) null else file.relativeTo(rootProject.projectDir).path to found
        }
        if (hits.isNotEmpty()) {
            logger.error("")
            logger.error("⚠️  发布内容里还有占位符，发版前请替换成真实值：")
            hits.forEach { (name, found) -> logger.error("   $name → ${found.joinToString()}") }
            logger.error("")
            throw GradleException("发布内容里还有 ${hits.size} 个文件含占位符")
        }
    }
}

// assembleRelease 是 variant 任务，配置期还不在 tasks 容器里，用惰性匹配
tasks.matching { it.name == "assembleRelease" }.configureEach {
    dependsOn(checkPlaceholders)
}

dependencies {
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    // WorkBuddy 登录页要在 WebView 里以「电脑版」身份渲染：
    // 页面读的是 navigator.userAgentData.mobile，而它在 WebView 里恒为 true，
    // 只有在文档开始前注入脚本才改得动（WebViewCompat.addDocumentStartJavaScript）。
    implementation("androidx.webkit:webkit:1.12.1")
    // Baseline Profile 的安装器：Android 12 以下也会在首次启动后应用 profile
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    baselineProfile(project(":baselineprofile"))
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("io.github.kyant0:backdrop:2.0.2")
    implementation("io.github.kyant0:shapes:1.2.1")
    // 只用 core 里的 QR 编码部分给 B 站扫码登录画码；R8 会把没用到的类削掉
    implementation("com.google.zxing:core:3.5.3")
    // 自定义配方的 YAML 解析：只用 SafeConstructor 读成 Map/List/标量，不构造任意对象
    implementation("org.yaml:snakeyaml:2.6")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20260814")

    // UI 回归测试：跑在模拟器/真机上，验证登录页、首页筛选、弹窗这些界面没被改坏。
    // Compose BOM 是 implementation 作用域，androidTest 不继承，这里要再写一次。
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.11.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// ---------------------------------------------------------------------------
// 真机保护闸：connected* 任务（connectedDebugAndroidTest 等）会把 APK 装到**所有**
// 连着的设备上。真机上装的是 release 包，调试测试包签名不同 → AGP 会先把 release 包
// 卸掉再装，应用私有数据（账号、登录凭据、设置）跟着全没。已经踩过两次
// （2026-12-23、2026-12-26），所以做成硬闸：真机连着就直接失败，一个包都不许落地。
//
// 单独跑模拟器：ANDROID_SERIAL=emulator-5556 ./gradlew connectedDebugAndroidTest
// ---------------------------------------------------------------------------
val checkNoPhysicalDeviceForConnectedTests = tasks.register("checkNoPhysicalDeviceForConnectedTests") {
    group = "verification"
    description = "connected* 任务只允许模拟器：真机连着时直接失败，避免卸载真机上的 release 包"
    doLast {
        val sdkDir = rootProject.file("local.properties").takeIf { it.exists() }?.let { f ->
            Properties().apply { f.inputStream().use { load(it) } }.getProperty("sdk.dir")
        } ?: System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")
        val adbName = if (System.getProperty("os.name").startsWith("Windows")) "adb.exe" else "adb"
        val adb = sdkDir?.let { File(it, "platform-tools/$adbName") }
        if (adb == null || !adb.exists()) {
            logger.warn("checkNoPhysicalDeviceForConnectedTests: 找不到 adb，跳过检查")
            return@doLast
        }
        val output = providers.exec {
            commandLine(adb.absolutePath, "devices")
            isIgnoreExitValue = true
        }.standardOutput.asText.get()
        val physical = output.lineSequence()
            .drop(1)
            .mapNotNull { line -> line.trim().split(Regex("\\s+")).firstOrNull() }
            .filter { it.isNotBlank() && !it.startsWith("emulator-") }
            .toList()
        val target = System.getenv("ANDROID_SERIAL")?.trim().orEmpty()
        if (target.isNotEmpty()) {
            if (!target.startsWith("emulator-")) {
                throw GradleException(
                    "ANDROID_SERIAL=$target 不是模拟器。connected* 任务会把调试包往它上面装，" +
                        "签名不符会先卸载上面的 release 包、把账号/凭据/设置一起清空。"
                )
            }
            return@doLast
        }
        if (physical.isNotEmpty()) {
            throw GradleException(
                "检测到真机连着：$physical。connected* 任务会把调试测试包装到所有设备上，" +
                    "签名不符会先卸载真机上的 release 包、把账号/凭据/设置一起清空。" +
                    "请拔掉真机，或设置 ANDROID_SERIAL=<模拟器序列> 只跑模拟器。"
            )
        }
    }
}

tasks.configureEach {
    if (name.startsWith("connected")) {
        dependsOn(checkNoPhysicalDeviceForConnectedTests)
    }
}
