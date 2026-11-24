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
