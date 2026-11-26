// 单独指定 R8/D8 版本（把 .class 转成安卓用的 dex 的工具）。
// 原因：本机 AI 用的 LiteRT-LM 0.20.0 是按 Java 25（class 文件版本 69）编译的，
// AGP 8.6 自带的 R8 最高只认到 Java 23，打包时会报「Unsupported class file major version 69」。
// 8.13.25 是 8.x 最后一版，已核对能读到版本 69；AGP 不用升级（升 AGP 要连带升 Gradle、KSP、Hilt）。
// 以后升级 AGP 到 8.13 或更高时，可以删掉这一段。
buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath("com.android.tools:r8:8.13.25")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
}
