# HyperBoom

对着屏幕上的字按住不动，等它炸开。

长按之后文字会拆成一个个可以单独点的词块，然后复制、搜索、翻译、编辑。

包名 `com.hyperboom` · minSdk 34 / targetSdk 36 / compileSdk 37 · arm64-v8a

**需要 root。** 没有 su 装不了。

---

## 怎么取到词

```
长按
 │
 ├─ TouchDaemon 读 /dev/input，数着手指按了多久
 │
 ├─ 从当前界面拿节点树，找到手指底下那段文字
 │
 └─ 浮层弹出选词面板
      │
      ├─ 点词块 → 复制 / 搜索 / 词典 / 分享
      └─ 进编辑 → 逐字改、加标点、标记
```

拿节点树的方式是 root 起一个 `app_process`，反射调
`UiAutomation.connectWithTimeout`，再 `getRootInActiveWindow`。
这条路只有 su 能走。

`UiAutomation` 是**全系统独占**的，同一时间只能有一个会话。所以 `RootNodeMain`
会算着空闲时间自己退出，不然你切走再切回来，新的会话就起不来，报
`UiAutomationService ... already registered`。

节点树上没有文字的应用（微信 8.0.78 就不给看），有两条路绕过去：

- **OCR**：截屏送进 ML Kit
- **传送门**：LSPosed 模块挂在小米传送门上，微信长按选词时直接把文字递过来

长按是**旁听**，不拦触摸事件，只是自己在旁边数时间——所以必须能读 `/dev/input`，
所以必须 root。

---

## 能干什么

| | |
| --- | --- |
| 大爆炸选词 | 长按炸开，逐字点、整词点、拖多段 |
| 文本编辑 | 单独一页，逐字改、拖光标、撤销重做 |
| 区域规避 | 给某个应用划一块地，按那儿不响应（挡"按住说话"） |
| 应用黑名单 | 整个应用不响应长按 |
| 搜索和词典 | 选中就搜，引擎可换 |
| OCR 兜底 | 节点树取不到就截图识别 |
| 传送门取词 | 微信长按选词直接收，见上 |
| 识别球 | 悬浮球，能拖能调参 |

---

## 编译

```bash
./build.sh verify     # 跑测试
./build.sh            # 打 release 包
```

```powershell
.\build-g.ps1            # 同上，Windows
.\build-g.ps1 test
```

要 JDK 25、Gradle 9.7.1、Android SDK build-tools 36.0.0 + platforms android-37。
SDK 路径写 `local.properties`，具体见 [README-BUILD.md](README-BUILD.md)。

### 签名

`app/build.gradle.kts` 里没有口令，四项都从 `local.properties` 读：

```properties
hb.storeFile=hyperboom.jks
hb.storePassword=...
hb.keyAlias=...
hb.keyPassword=...
```

少一项就直接报错，不会给你一个装不上的包。

仓库里没放密钥，自己 `keytool` 生成一个，命令在 README-BUILD 里。
**别拿我的签名身份发版。**

---

## 代码在哪

```
app/src/main/kotlin/com/hyperboom/
├── capture/   取词：root 节点树、触摸 daemon、OCR、传送门   (44)
├── core/      配置、日志、黑名单、区域规避、配色            (30)
├── hook/      LSPosed 模块，传送门和保活                    (9)
├── service/   前台服务、浮层、编辑输入                      (12)
├── toolbox/   搜索、分享、地图、拨号                        (4)
├── touch/     触摸监听和手势判定                            (5)
├── ui/        主界面、设置、选词面板、编辑页                (76)
└── diag/      诊断和缺陷报告                                (4)

app/src/test/  89 个测试文件
```

十来个 Kotlin 文件加起来三万八千行左右。

`ui/overlay/` 那几个文件容易搞混：

| 文件 | 管什么 |
| --- | --- |
| `BoomOverlayContent.kt` | 浮层最外层，按结果类型分发，管转场 |
| `TextPanel.kt` | 大爆炸选词页本身 |
| `BoomEditPanel.kt` | 编辑模式 |
| `BoomSplitPanel.kt` | 分栏对照 |
| `CopySwallow.kt` | 复制和删除时词块飞进按钮的动画 |

---

## 有些事得先说

**`BoomRelayReceiver` 谁都能调。** 那个广播目前只靠 `RELAY_KEY` 这个明文标记过滤，
不是签名校验。别的应用能伪造一条「用户长按了这段文字」，把任意文本塞进浮层，
或者骗它去截指定区域做 OCR。要真修得让 hook 那边对 Intent 内容做签名，
得先跟 libxposed 侧定密钥，还没做。

**只在小米上试过。** 传送门 hook 和保活都依赖 MIUI 的东西，换别的 ROM 就只剩
root 取词。只打 arm64-v8a，minSdk 34。

**`UiAutomation` 会跟别的同类工具抢。** 同时开两个对 `uiautomator` 这类接口动手的
应用，谁也拿不到会话。

**文案全写死在 Kotlin 里**，`strings.xml` 只有 66 条，没做多语言。
`BoomEditPanel`、`BoomRunService`、`BoomSplitPanel`、`BoomOverlayController`、
`TextPanel` 都过了一千五百行，早该拆。测试只有 JVM 单元测试（968 个用例），
触摸和浮层这些链路全靠人工上机点。

---

## 想帮忙

提 issue、提 PR 都行。报 bug 的话走 `设置 → 诊断 → 导出缺陷报告`，
日志、设备信息、节点树快照一次打齐，比截图好用。

改代码之前先 `./build.sh verify`，968 个用例十几秒跑完。

---

## 致谢

这个项目能做成，很大程度是照着 **[BigBang](https://github.com/CashewTeam/BigBang_NovaText)**
（CashewTeam 的 NovaText 大爆炸）做的。

感谢 CashewTeam 把这个东西做出来并且开源。

另外用了这些：

- [Miuix](https://github.com/miuix-kotlin-multiplatform) — 界面组件
- [libxposed](https://github.com/libxposed/api) — LSPosed 模块框架
- [ML Kit](https://developers.google.com/ml-kit) — 文字识别

---

`docs/` 里是各阶段的实现记录：

- [编辑页进度](docs/edit-ui-progress.md)
- [按住说话规避](docs/hold-control-proposal.md)
- [传送门分流](docs/portal-routing-0.6.5.md)
- [PP-OCRv6 接入](docs/ppocr6-migration.md)
- [0.6.20 发布记录](docs/release-0.6.20.md)

---

## 许可

GPL-3.0。见 [LICENSE](LICENSE)。

简单说：你可以随便用、改、分发，但**改完再分发必须同样开源**，
并且保留版权声明。想闭源套壳商用就不行。
