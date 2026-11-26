-keep class com.booknext.app.data.remote.dto.** { *; }
-keep class com.booknext.app.data.local.db.** { *; }
-keepattributes Signature
-keepattributes *Annotation*

# Apache POI
-keep class org.apache.poi.** { *; }
-keep class org.openxmlformats.** { *; }
-keep class com.microsoft.schemas.** { *; }
-keep class org.apache.xmlbeans.** { *; }
-dontwarn org.apache.poi.**
-dontwarn org.openxmlformats.**
-dontwarn org.apache.xmlbeans.**

# Readium
-keep class org.readium.** { *; }
-dontwarn org.readium.**

# DataStore Preferences
-keepclassmembers class * extends androidx.datastore.preferences.protobuf.GeneratedMessageLite {
    <fields>;
}

# Gson
-keepattributes EnclosingMethod
-keep class sun.misc.Unsafe { *; }

# OkHttp / Retrofit
-dontwarn okhttp3.**
-dontwarn retrofit2.**
-keep class retrofit2.** { *; }
-keepattributes Throws**

# Apache POI / XMLBeans / Log4j 引用的桌面端可选依赖，安卓上不存在、也用不到（R8 报 Missing class）
-dontwarn aQute.bnd.annotation.**
-dontwarn com.github.javaparser.**
-dontwarn com.microsoft.schemas.**
-dontwarn com.sun.org.apache.**
-dontwarn java.awt.**
-dontwarn javax.xml.stream.**
-dontwarn net.sf.saxon.**
-dontwarn org.apache.maven.**
-dontwarn org.apache.tools.**
-dontwarn org.osgi.framework.**
-dontwarn org.apache.logging.log4j.**

# PDFBox-Android（PDF 文字层、书签、重排）：内部靠反射加载字体和过滤器，整体保留
-keep class com.tom_roush.** { *; }
-dontwarn com.tom_roush.**
-dontwarn com.gemalto.jp2.**
-dontwarn org.bouncycastle.**

# Hilt 的 ViewModel 表按类名做键：混淆后不同的 ViewModel 可能被改成同一个名字或被合并，
# 启动时报「Multiple entries with same key」闪退（2026-11-25 正式版测试发现）。保留 ViewModel 的类名和构造函数。
-keepnames class * extends androidx.lifecycle.ViewModel
-keep class * extends androidx.lifecycle.ViewModel { <init>(...); }
-keepnames @dagger.hilt.android.lifecycle.HiltViewModel class *

# 划线的波浪线样式：Readium 按类名把它和 HTML 模板对应起来，保留类名和 Parcelable 的 CREATOR
-keep class com.booknext.app.ui.reader.epub.WavyStyle { *; }
# AI 结果缓存表（Room 实体和 DAO 在 ai 包里）
-keep class com.booknext.app.ai.AiCacheEntity { *; }

# ML Kit 文字识别（扫描版 PDF）：库自带混淆规则；这里只压掉它引用、但安卓上用不到的类的警告
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**

# 离线翻译 JNI：原生代码按类名和方法名找 Java_com_booknext_app_offline_LlamaNative_*，不能混淆
-keep class com.booknext.app.offline.LlamaNative { native <methods>; *; }
