# 创建时间：2026-06-20 12:00:00
#
# R8 keep 规则：AGP 8.13.2 fullMode 默认开启。
# 现代 AndroidX 库（kotlinx.serialization 1.8.0 / OkHttp 5.4.0 / Coil 3.2.0 /
# Media3 1.10.1 / Compose BOM 2026.06.00 / DataStore 1.1.7）均自带 consumer rules，
# R8 会自动应用，无需手动 keep。本文件只保留调试便利与少量兜底。

# --- 通用调试便利：保留行号与源文件名，崩溃栈可读 ---
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-keepattributes Signature,Exceptions,InnerClasses,EnclosingMethod
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,AnnotationDefault

# --- native 方法：项目含 libandroidx.graphics.path.so / libdatastore_shared_counter.so ---
-keepclasseswithmembernames class * { native <methods>; }

# --- OkHttp 5.4.0：R8 自动应用 JAR 内 consumer rules，仅消除 JSSE Provider 探测噪音 ---
-dontwarn org.bouncycastle.jsse.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.javax.net.ssl.**

# --- Kotlin 协程：R8 full mode 下保留 Continuation 签名，避免协程状态机被误裁 ---
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation

# --- 异常类型名：错误详情弹窗与 logcat 都把类名直接展示给用户排障 ---
# R8 会把 app 自定义异常（如 EmbyHttpException）改名成 c / f9.c，弹窗里就成了「异常：c」。
# 只保名、不阻优化/裁剪；会连带保留三方异常名（mapping 实测 125 个，字典体积略增），换来详情弹窗可读。
-keepnames class * extends java.lang.Throwable

# --- 调试：输出 R8 最终合并规则（排查冗余时启用） ---
# -printconfiguration build/outputs/logs/r8-configuration.txt
