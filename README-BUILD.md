# HyperBoom 构建说明

当前版本 **1.0 / versionCode 100**。本文只讲怎么把包编出来；
项目概览见 [README.md](README.md)。

---

## 一、环境

| 组件 | 版本 |
| --- | --- |
| JDK | 25 |
| Gradle | 9.7.1（仓库自带 wrapper，也可用 `./gradlew`） |
| Android SDK | build-tools 36.0.0 + platforms android-37 |

`local.properties` 里写 SDK 路径（这个文件不进版本库）：

```properties
sdk.dir=/path/to/android-sdk
```

Windows 上反斜杠要转义：

```properties
sdk.dir=C\:\\android-sdk
```

Gradle 和 JDK 通常不必单独设环境变量——`./gradlew` 会读 `JAVA_HOME`；
如果你的 JDK 不是 25，在 `gradle.properties` 或 IDE 里指定工具链即可。

---

## 二、签名

`app/build.gradle.kts` 里**没有任何口令**。它从 `local.properties` 读四项：

```properties
hb.storeFile=hyperboom.jks
hb.storePassword=...
hb.keyAlias=...
hb.keyPassword=...
```

四个都能读到，构建才继续；缺一个就**在配置阶段抛异常**：

```
缺少签名配置：local.properties 需要有 hb.storeFile / hb.storePassword /
hb.keyAlias / hb.keyPassword 四项。
```

这是刻意的。如果读不到就跳过 `signingConfig`，AGP 只会打一行 WARNING
然后产出一个**未签名**的 `app-release.apk`——装的时候才报
`INSTALL_PARSE_FAILED_NO_CERTIFICATES`，离出错点太远。

**仓库里没有密钥文件。** 自己构建要先生成一个：

```bash
keytool -genkeypair -v \
  -keystore hyperboom.jks \
  -alias youralias \
  -keyalg RSA -keysize 2048 -validity 10000
```

然后把生成的四项填进 `local.properties`。`local.properties` 和 `*.jks`
都在 `.gitignore` 里，不会被提交。

`hb.storeFile` 的路径相对于项目根目录。

---

## 三、编

### 脚本

```bash
# Linux / macOS / Termux
./build.sh verify     # 单元测试
./build.sh            # 只出 release
./build.sh debug      # debug
./build.sh clean      # 清理
```

```powershell
# Windows
.\build-g.ps1
.\build-g.ps1 test
.\build-g.ps1 debug
.\build-g.ps1 clean
```

### 直接调 Gradle

```bash
./gradlew assembleRelease
./gradlew testDebugUnitTest
```

产物：

```
app/build/outputs/apk/release/app-release.apk
app/build/outputs/apk/debug/app-debug.apk
```

---

## 四、构建耗时

参考数据（i5-9400 6C/6T、16GB、暖 daemon）：

| 场景 | 耗时 |
| --- | --- |
| `assembleRelease`（增量，配置缓存命中） | 约 1 分 30 秒 |
| `assembleRelease`（改一个文件） | 约 2 分 30 秒 |
| 冷启动 daemon | 约 4 分 40 秒 |

### 参数是怎么调的

`gradle.properties` 里的内存和并行参数是实测出来的：

| 配置 | 时间 |
| --- | --- |
| `--no-daemon --max-workers=1`（基线） | 200.2s |
| daemon + 默认 workers | 162.4s |
| **`-Xmx2g` + Kotlin `-Xmx1536m` + `workers.max=4`** | **105.2s** |

几个结论：

- **别用 `--no-daemon` / `--max-workers=1`**，实测多花约 80 秒。
- `-Xmx3g` 并没有更快（119.9s），2g 反而更稳——机器只有 16GB 的时候，堆开太大
  会让 OS 开始换页。
- 常驻内存从 5.5GB 降到约 4.0GB（Gradle 2714MB + Kotlin daemon 1439MB）。
- `--rerun-tasks` 会同时废掉构建缓存和增量编译，只适合做冷对比测量，日常别用。

机器配置不同的话这组数字只能参考个趋势，具体值自己测。

---

## 五、release 包里没有调试工具

`capture/` 和 `diag/` 下有一批 `*ProbeMain` / `NodeDumpMain`：直接读
`/dev/input`、dump 节点树、跑微信韧性探针。这些是开发期现场调试入口，
**不进 release 包**。

做法在 `app/proguard-rules.pro`：早期有一条通配规则

```proguard
-keepclasseswithmembers class * {
    public static void main(java.lang.String[]);
}
```

它把所有带 `main` 的类都保了下来，R8 一个都没删。现在改成**逐个点名**保留
真正需要的四个入口（`TouchDaemon`、`RootNodeMain`、`ProbeIoctl`、
`ProbeTouchDevice`），其余没有 `-keep` 的类在 shrink 阶段整类删除。

验证方式（解包后搜 dex）：

```bash
# 应全部 gone
NativeToolbarProbeMain / OrbLifecycleProbeMain / PortalRoutingProbeMain
VoiceControlProbeMain / WeChatResilienceProbeMain / NodeDumpMain / LogClearProbeMain

# 应保留
TouchDaemon / RootNodeMain / ProbeIoctl / ProbeTouchDevice
```

> release 开了 `isMinifyEnabled` + `isShrinkResources`。
> **不要用"dex 里搜类名"的方式判断普通类有没有进去**——开了 R8 之后
> 类名会被混淆，搜不到是正常的。只有上面那批 `-keep` 过的入口保留原名。

---

## 六、构建脚本的三个坑

**不能碰 `android.sourceSets`。** AGP 9 里一旦动它，`*CompileClasspath`
就只剩 `kotlin-stdlib`，`MainActivity` 连 `ComponentActivity` 都解析不到。
试过的三种写法都不行：

- `sourceSets { getByName("release") { ... } }` → `SourceSet with name 'release' not found`
  （release 源码集由变体 API 在 `android {}` 之后才注册）
- 在 `KotlinCompile` 任务上挂 `exclude` → 它不是 `SourceTask`，强转 ClassCastException；
  `sourceFiles` 是 internal、没有 `setSourceFiles`
- `sourceSets.main.kotlin.exclude(...)` → 解析成 `Configuration.exclude`，类型不匹配

**`-assumenosideeffects` 别乱用。** R8 会报警告：规则同时匹配到了
`java.lang.Object` 的 `clone` / `equals` / `finalize` 等方法，一旦被当成
"无副作用"删掉会影响所有类。

**`build.gradle.kts` 里 `import java.util.Properties` 必须放文件顶部。**
Kotlin DSL 里 `java` 这个名字被 AGP 的 `java { }` 扩展遮蔽，
写 `java.util.Properties` 会解析成 `java(扩展).util` → Unresolved reference。

---

## 七、测试

```bash
./build.sh verify
# 或
./gradlew testDebugUnitTest
```

89 个测试文件、968 个用例，全部是 JVM 单元测试。没有 instrumentation 测试，
触摸判定、浮层渲染、取词链路依赖人工上机验证。
