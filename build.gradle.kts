// 单独指定 R8/D8 版本（把 .class 转成安卓用的 dex、正式版混淆压缩都用它）。
// 原因：本机 AI 用的 LiteRT-LM 0.20.0 是按 Java 25（class 文件版本 69）编译的，带的是 Kotlin 2.4 元数据；
// AGP 8.6 自带的 R8 8.6.17 两样都读不了，打包时报「Unsupported class file major version 69」，
// 还会刷出几十万行「读不懂 Kotlin 元数据」的警告。
// 选 9.1.57 的依据：
//   - 安卓官方「Kotlin 版本所需的 AGP / D8 / R8 版本」表：Kotlin 2.4 需要 R8 9.1.29 以上，AGP 8.5.2 以上可以这样单独替换；
//   - 已拆 jar 核对：9.1.57 能读到 class 版本 70（8.13.25 只到 69，而且不支持 Kotlin 2.4 元数据）。
// 测试版（D8）和正式版混淆（R8）都走这个版本。AGP、Gradle 不用升级。
// 以后把 AGP 升到自带 R8 ≥ 9.1.29 的版本时，可以删掉这一段。
buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath("com.android.tools:r8:9.1.57")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
}
