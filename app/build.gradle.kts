plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

// Room schema 导出：数据库进入多阶段迁移后，schema JSON 必须随代码提交，迁移测试才有稳定基线。
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// 版本号：GitHub Actions 打包时传 -PversionCode=<运行编号 + 100>；本机打包默认 2
val ciVersionCode = (project.findProperty("versionCode") as String?)?.toIntOrNull() ?: 2

// 正式签名：GitHub 上由仓库加密变量提供（见 .github/workflows/build.yml）；本机没有时退回调试签名。
// 证书备份在 G:\code\.secrets\booknext-reader-release.p12（口令在同目录的 .txt），丢了就不能覆盖安装新版本。
val ksFile: String? = System.getenv("ANDROID_KS_FILE")?.takeIf { it.isNotBlank() }
val ksPass: String? = System.getenv("ANDROID_KS_PASS")
val ksAlias: String? = System.getenv("ANDROID_KEY_ALIAS")

// 离线翻译的原生库（llama.cpp + 腾讯 STQ 内核）：GitHub Actions 按固定提交拉取源码，路径放在 LLAMA_CPP_DIR。
// 本机没有源码时不编原生部分，App 照常能编译，离线翻译显示「这个版本不含离线翻译引擎」。
val llamaDir: String? = ((project.findProperty("llamaDir") as String?) ?: System.getenv("LLAMA_CPP_DIR"))?.takeIf { it.isNotBlank() }
val withNative: Boolean = llamaDir != null && file("$llamaDir/CMakeLists.txt").exists()

// 正式版按处理器拆成两个安装包（第 3 轮第 8 项加了本机 AI 的原生库，两份放一起会超过服务器 60 MB 上限）：
//   arm64-v8a → 手机在线更新用（上传到书库服务器）；x86_64 → 只给 GitHub 上的虚拟手机测试正式版用。
// 测试版、单元测试照旧打成一个包（同时含 arm64 和 x86_64）。按这次 Gradle 要跑的任务名判断是不是在打正式版。
val buildingRelease: Boolean = gradle.startParameter.taskNames.any { it.contains("Release", ignoreCase = true) }
val shippedAbis = listOf("arm64-v8a", "x86_64")

android {
    namespace = "com.booknext.app"
    compileSdk = 35
    // NDK 版本：Actions 上用运行器里自带的最新 NDK（build.yml 传 ANDROID_NDK_VERSION），避免再下载
    System.getenv("ANDROID_NDK_VERSION")?.takeIf { it.isNotBlank() }?.let { ndkVersion = it }

    defaultConfig {
        applicationId = "com.booknext.app"
        minSdk = 26
        targetSdk = 35
        versionCode = ciVersionCode
        versionName = "3.0.$ciVersionCode"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // 只打 64 位手机（arm64）和 GitHub 上虚拟手机（x86_64）的原生库：文字识别带原生库，四种架构都打会让安装包大很多
        // 测试版：两种处理器放进同一个包；正式版改由下面的 splits 按处理器拆包（两者不能同时设置）
        if (!buildingRelease) {
            ndk {
                abiFilters += shippedAbis
            }
        }
        buildConfigField("boolean", "HAS_OFFLINE_MT", withNative.toString())
        if (withNative) {
            externalNativeBuild {
                cmake {
                    arguments += listOf("-DLLAMA_DIR=$llamaDir", "-DANDROID_STL=c++_static")
                    // 离线翻译引擎只编这两种处理器（llama.cpp 的 arm64 加速参数在 32 位上编不过）
                    abiFilters += shippedAbis
                }
            }
        }
    }

    if (withNative) {
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
            }
        }
    }

    splits {
        abi {
            isEnable = buildingRelease
            reset()
            include(*shippedAbis.toTypedArray())
            isUniversalApk = false
        }
    }

    signingConfigs {
        // 2026-12-05 排查记录：测试版（debug）原来没有显式配置签名，用 Gradle 默认行为——
        // 去读本机 ~/.android/debug.keystore，不存在就当场生成新的。GitHub Actions 每次都是
        // 全新虚拟机，这个文件永远不存在，于是每次 CI 构建出来的测试版签名都不一样，装在真机上
        // 时后一个版本会被系统当成"签名冲突"拒绝覆盖安装（不是真的有残留软件没卸干净）。
        // 改成固定读仓库里提交的 keystores/booknext-debug.p12（详见同目录 README.md），
        // 以后随便构建多少次签名都一致。
        getByName("debug") {
            storeFile = file("$rootDir/keystores/booknext-debug.p12")
            storeType = "pkcs12"
            keyAlias = "booknextdebugkey"
            storePassword = "booknext-debug"
            keyPassword = "booknext-debug"
        }
        create("release") {
            if (ksFile != null) {
                storeFile = file(ksFile)
                storeType = "pkcs12"
                keyAlias = ksAlias
                // PKCS12 证书库里，私钥和证书库共用同一个口令
                storePassword /* 证书库口令 */ = ksPass
                keyPassword /* 私钥口令 */ = ksPass
            }
        }
    }

    buildTypes {
        // 本机排障包：沿用正式签名，可覆盖安装到真机并保留书库/笔记；
        // 同时保持 debuggable、关闭混淆，便于 adb 抓完整日志和调试。
        create("diagnostic") {
            initWith(getByName("debug"))
            isDebuggable = true
            isMinifyEnabled = false
            isShrinkResources = false
            versionNameSuffix = "-diag"
            signingConfig = if (ksFile != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (ksFile != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    applicationVariants.configureEach {
        val vName = mergedFlavor.versionName
        outputs.configureEach {
            val apk = (this as? com.android.build.gradle.internal.api.BaseVariantOutputImpl)
            if (apk != null) {
                // 正式版按处理器拆包后，文件名带上处理器（arm64-v8a / x86_64），不然两个包重名
                val abi = apk.getFilter("ABI")
                apk.outputFileName = "BookNext-v${vName}-${name}" + (if (abi != null && !name.contains(abi)) "-$abi" else "") + ".apk"
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }

    sourceSets {
        getByName("androidTest").assets.srcDir("$projectDir/schemas")
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    packaging {
        // 原生库压缩后放进安装包（装到手机上时系统再解压），安装包小很多；本机 AI 的 LiteRT-LM 和文字识别都有较大的原生库
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/DEPENDENCIES"
            excludes += "/META-INF/LICENSE*"
            excludes += "/META-INF/NOTICE*"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    }
}

configurations.all {
    exclude(group = "com.android.support")
    resolutionStrategy {
        force("androidx.core:core:1.13.1")
        force("androidx.media:media:1.7.0")
    }
}

dependencies {
    // Desugaring (required by Readium)
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.4")

    // Core
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.android)

    // Compose
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    debugImplementation(libs.compose.ui.tooling)

    // Room
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    implementation(libs.sqlite.bundled)
    ksp(libs.room.compiler)

    // OkHttp（翻译用）
    implementation(libs.okhttp)

    // Coil
    implementation(libs.coil.compose)

    // Readium (inline 坐标，不依赖 libs.versions.toml)
    implementation("org.readium.kotlin-toolkit:readium-shared:3.1.2")
    implementation("org.readium.kotlin-toolkit:readium-streamer:3.1.2")
    implementation("org.readium.kotlin-toolkit:readium-navigator:3.1.2")

    // Apache POI — Word (.docx/.doc) 解析
    implementation("org.apache.poi:poi-ooxml:5.2.5") {
        exclude(group = "org.apache.xmlbeans", module = "xmlbeans")
    }
    implementation("org.apache.xmlbeans:xmlbeans:5.2.0")
    // Markwon — Markdown 渲染
    implementation("io.noties.markwon:core:4.6.2")
    implementation("io.noties.markwon:html:4.6.2")

    // PDFBox（Apache 2.0）：PDF 文字层、书签、搜索、重排
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // 桌面小部件（Jetpack Glance）、启动加速（Baseline Profile 安装器）
    implementation("androidx.glance:glance-appwidget:1.1.0")
    implementation("androidx.profileinstaller:profileinstaller:1.3.1")
    // 按书封面取色
    implementation("androidx.palette:palette-ktx:1.0.0")
    // 扫描版 PDF 文字识别：ML Kit 中文识别的内置模型版（模型打包进 App，不依赖谷歌服务；能认简繁中文和英文）
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")

    // 本机 AI（第 3 轮第 8 项）：谷歌 LiteRT-LM，在手机上跑 Gemma 4（模型在 App 里下载或自己导入，不打进安装包）
    implementation(libs.litertlm.android)

    // 离线神经语音（TTS/ASR）：官方 Android 运行时，模型在 App 内按需下载
    implementation(files("libs/sherpa-onnx-2.0.4.aar"))
    implementation("org.apache.commons:commons-compress:1.27.1")

    // DataStore
    implementation(libs.datastore.preferences)

    implementation(libs.work.runtime.ktx)
    implementation(libs.hilt.work)
    ksp(libs.androidx.hilt.compiler)

    // Hilt
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    // Hilt 2.57 自带的 Kotlin 元数据读取库只认到 2.2；项目现在用 Kotlin 2.3 编译（LiteRT-LM 要求），
    // 给 Hilt 的处理器换一个新版读取库（谷歌 LiteRT-LM 官方说明里的做法），能读 2.3 / 2.4
    ksp("org.jetbrains.kotlin:kotlin-metadata-jvm:2.4.21")
    annotationProcessor("org.jetbrains.kotlin:kotlin-metadata-jvm:2.4.21")
    implementation(libs.hilt.navigation.compose)

    // Test
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.androidx.test.ext)
    androidTestImplementation(libs.compose.ui.test)
    androidTestImplementation(libs.room.testing)
}
