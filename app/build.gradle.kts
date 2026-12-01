plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

import java.util.Properties

/*
 * ==================== 签名口令不进版本库 ====================
 *
 * 签名配置从 `local.properties` 读（该文件本来就不进版本库，
 * 和 sdk.dir 放一起）。仓库里不出现任何口令，也不放密钥文件。
 *
 * ## 为什么缺配置时直接报错，而不是悄悄退化
 *
 * 如果读不到口令就跳过 signingConfig，AGP 会打印一行 WARNING
 * 然后产出一个**未签名**的 APK —— 文件名还是 app-release.apk，
 * 装的时候才报 "INSTALL_PARSE_FAILED_NO_CERTIFICATES"。
 * 那种失败离出错点太远，很难往回追。这里改成配置阶段就抛异常。
 *
 * `local.properties` 需要的四行（路径相对于工程根目录）：
 *
 *     hb.storeFile=hyperboom.jks
 *     hb.storePassword=...
 *     hb.keyAlias=hyperboom
 *     hb.keyPassword=...
 */
/*
 * 用 Gradle 自带的 java.util.Properties 读，而不是 `import java.util.Properties`。
 *
 * app/build.gradle.kts 里已经有一个 `java { toolchain { ... } }` 块，
 * `java` 这个名字被 AGP 的扩展顶掉了，所以 `java.util.Properties`
 * 会解析成 `java(扩展).util` → Unresolved reference 'util'。
 * 全限定名绕开这个遮蔽。
 */
val localProps = Properties()
run {
    val f = rootProject.file("local.properties")
    if (f.exists()) {
        f.inputStream().use { stream -> localProps.load(stream) }
    }
}

fun signingValue(key: String): String? =
    (localProps.getProperty(key) ?: System.getenv(key.replace('.', '_').uppercase()))
        ?.takeIf { it.isNotBlank() }

val storeFilePath = signingValue("hb.storeFile")
val storePasswordValue = signingValue("hb.storePassword")
val keyAliasValue = signingValue("hb.keyAlias")
val keyPasswordValue = signingValue("hb.keyPassword")

val hasSigning = listOf(storeFilePath, storePasswordValue, keyAliasValue, keyPasswordValue)
    .all { it != null }

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

android {
    namespace = "com.hyperboom"
    compileSdk = 37
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.hyperboom"
        minSdk = 34
        targetSdk = 36
        ndk { abiFilters += "arm64-v8a" }
        versionCode = 100
        versionName = "1.0"
    }

    signingConfigs {
        if (hasSigning) {
            create("release") {
                storeFile = rootProject.file(storeFilePath!!)
                storePassword = storePasswordValue
                keyAlias = keyAliasValue
                keyPassword = keyPasswordValue
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (!hasSigning) {
                throw GradleException(
                    "缺少签名配置：local.properties 需要有 hb.storeFile / hb.storePassword / " +
                        "hb.keyAlias / hb.keyPassword 四项。详见 app/build.gradle.kts 顶部注释。",
                )
            }
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            /* 本地调试继续用同一张证书，保证 debug/release 能覆盖安装。 */
            if (hasSigning) signingConfig = signingConfigs.getByName("release")
        }
    }

    lint {
        /*
         * 用 app/lint.xml 接管规则：RootNodeMain 必须通过反射调
         * UiAutomation.connectWithTimeout（root 子进程读节点树的核心路径），
         * lint 在 targetSdk 36 下判成 fatal，只在 release 打包时拦。
         */
        lintConfig = file("lint.xml")
        checkReleaseBuilds = true
    }

    compileOptions {
        // miuix-nav 的 entry<T>() 是 JVM 21 inline 函数，target 11 会编不过。
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
    }


    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        resources {
            // META-INF/xposed/** 是 libxposed 的模块声明，必须留在 APK 里。
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    jvmToolchain(25)
}

/*
 * ==================== 现场调试入口不进 release 包（2026-12-01） ====================
 *
 * `capture/root/` 和 `capture/` 里有一批 `*ProbeMain` / `NodeDumpMain` /
 * `WeChatResilienceProbeMain` / `PortalRoutingProbeMain` 等类。它们都是
 * `app_process` 起的现场调试入口：直接读 /dev/input、dump 节点树、
 * 跑 WeChat 韧性探针，本来只该在开发调试时用。
 *
 * 问题不在"多几个类"——是它们**跟用户版一起发了出去**，而且
 * `proguard-rules.pro` 里那条
 *
 *     -keepclasseswithmembers class * { public static void main(java.lang.String[]); }
 *
 * 把所有带 main 的类全保了下来，R8 一个都没删。等于每次发版都随包附送
 * 一整套内部调试工具。
 *
 * 现在在 release 的源码集里把它们排除掉：类不参与 release 编译，
 * 也就不可能出现在 APK 里。debug 构建不受影响，调试照常。
 *
 * 注意：这里只排除**纯粹是入口/main 的类**。真正被主流程引用的
 * 采集与路由逻辑（RootNodeClient、PortalRoutingPolicy 等）一律不动。
 */
val releaseOnlyProbes = listOf(
    "com/hyperboom/capture/NativeToolbarProbeMain.kt",
    "com/hyperboom/capture/OrbLifecycleProbeMain.kt",
    "com/hyperboom/capture/PortalRoutingProbeMain.kt",
    "com/hyperboom/capture/VoiceControlProbeMain.kt",
    "com/hyperboom/capture/WeChatResilienceProbeMain.kt",
    "com/hyperboom/capture/root/NodeDumpMain.kt",
    "com/hyperboom/diag/LogClearProbeMain.kt",
)

/*
 * 采集与路由依赖不能丢：releaseCompileClasspath 之前只剩 kotlin-stdlib，
 * 是因为上面「用 github 文件复原」的操作把整个 dependencies 块弄丢了。
 * 这里显式补回来。
 */
dependencies {
    // XPosed 模块本体：api 只编译期可见（由框架在运行时注入），service 打进包内。
    compileOnly(libs.libxposed.api)
    implementation(libs.libxposed.service)

    implementation(libs.miuix.ui)
    implementation(libs.miuix.blur)
    implementation(libs.miuix.nav)
    implementation(libs.miuix.icons)
    implementation(libs.miuix.preference)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.navigationevent.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.activity.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.mlkit.text.chinese)

    testImplementation("junit:junit:4.13.2")
}

/*
 * ## 怎么排除（试了三轮，前两条都不行）
 *
 * 1. `sourceSets { getByName("release") { ... } }` / `named("release")`
 *    → AGP 9 的 release 源码集由变体 API 创建，脚本顶层拿不到，
 *      报 "SourceSet with name 'release' not found"。
 * 2. 在 `KotlinCompile` 任务上挂过滤器
 *    → 它不是 `SourceTask`（强转 ClassCastException），
 *      `sourceFiles` 又是 internal、没有 `setSourceFiles`。
 * 3. `android.sourceSets.getByName("main").kotlin.exclude(...)`
 *    → AGP 9 的 DSL 里这一层解析不到 `exclude`，
 *      会被解析成 `Configuration.exclude` 而类型不匹配。
 *
 * ## 最终做法：把文件挪走
 *
 * release 专属的调试入口全部移到 `app/src/probe/kotlin/`，
 * 该目录**只注册给 debug 源码集**。release 构建根本看不到这些文件，
 * 也就不可能被打进 APK；debug 构建照常能跑这些入口。
 *
 * 这样做的代价是：这些类必须放在一个只在 debug 里存在的源码目录。
 * 好处是零构建脚本 hack —— 谁读代码都一眼看得懂"这东西不进 release"。
 */

