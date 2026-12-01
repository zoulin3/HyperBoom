-dontwarn androidx.compose.**
-keep class androidx.compose.runtime.** { *; }

-keep class top.yukonga.miuix.kmp.basic.** { *; }
-keep class top.yukonga.miuix.kmp.preference.** { *; }
-keep class top.yukonga.miuix.kmp.theme.** { *; }
-keep class top.yukonga.miuix.kmp.blur.** { *; }

# ORT JNI 通过类名/方法名访问 Java tensor、session 与枚举，release 不得混淆。

# libxposed 由框架在运行时注入，入口类名写死在 java_init.list 里，不能被混淆改名。
-keep class com.hyperboom.hook.** { *; }
-keep class io.github.libxposed.** { *; }
-dontwarn io.github.libxposed.**

# 保留行号便于崩溃定位（bug 报告要用）
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ==================== app_process 入口 ====================
# TouchDaemon / RootNodeMain 是通过 `app_process /system/bin <类名>` 由 root 侧
# 直接启动的**独立进程入口**，类名和 main 方法写死在脚本与 Java 代码里。
# 被 R8 混淆或裁掉后，daemon 会以 ClassNotFoundException 崩溃
# （实测：release 包里搜不到 com.hyperboom.capture.root.TouchDaemon）。
#
# 注意这里**逐个点名**，不要用 `-keepclasseswithmembers class * {
# public static void main(...) }`。那条通配规则会把所有现场调试入口
# （*ProbeMain / NodeDumpMain 等）一起保下来，等于每次发版都随包
# 附送一整套内部调试工具 —— 它们本来只该在开发机上用。
-keep class com.hyperboom.capture.root.TouchDaemon { *; }
-keep class com.hyperboom.capture.root.RootNodeMain { *; }
-keep class com.hyperboom.diag.ProbeIoctl { *; }
-keep class com.hyperboom.diag.ProbeTouchDevice { *; }

# ==================== 现场调试入口：release 一律不留（2026-12-01） ====================
#
# 这些类都是 `app_process` 起的调试工具：直接读 /dev/input、dump 节点树、
# 跑微信韧性探针、导出日志。源码留在仓库里方便开发，
# 但**用户版不该装这些能力**。
#
# 做法是：不写 -keep，也不保留任何通配 keep 规则，让 R8 在 shrink 阶段
# 判定它们不可达后整类删除。
#
# 早期这里用过 `-assumenosideeffects class X { *; }`，R8 会为每一条报警告：
# 该规则同时匹配到了 java.lang.Object 的 clone/equals/finalize 等方法，
# 一旦真被当成"无副作用"删掉会影响所有类。改回"靠不可达自然裁剪"。
#
# Synthetic portal fixture 类只被上面那批 probe 引用，跟着一起被裁剪，不需要 -keep。

# ML Kit 自带 consumer rules；这里只兜一层，避免 R8 把识别入口裁掉。
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**
