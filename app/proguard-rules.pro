# ===== 基础保留规则 =====

# 四大组件由 manifest 引用，名字不能变
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Service
-keep public class * extends android.app.Application
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.content.ContentProvider
-keep public class * extends android.view.View { *; }
-keep public class * extends android.app.Fragment
-keep public class * extends androidx.fragment.app.Fragment

# 自定义 View 在 layout 里以全限定名引用，必须保留
-keep class com.runfast.app.RouteMapView { *; }
-keep class com.runfast.app.MiniMapView { *; }

# FileProvider
-keep class androidx.core.content.FileProvider { *; }

# Parcelable / Serializable
-keep class * implements android.os.Parcelable { *; }
-keep class * implements java.io.Serializable { *; }

# 枚举
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# R 资源
-keep class **.R$* { *; }

# 保留行号，崩溃日志还能看
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ===== 混淆强度 =====

# 把所有类塞进默认包，反编译后满屏 a/b/c
-repackageclasses ''

# 允许改访问修饰符
-allowaccessmodification

# 优化轮数
-optimizationpasses 5

# 不打印混淆映射到控制台

# 移除日志（release 时把 Log.d/v 去掉）
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# 保留回调接口方法名（内部类实现的接口）
-keepclassmembers class * {
    public void onChecked(...);
    public void onProgress(...);
    public void onDownloaded(...);
    public void onTick(...);
    public void onFinished(...);
}
