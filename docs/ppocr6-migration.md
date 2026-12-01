# HyperBoom：ML Kit → PP-OCRv6 small 接入记录

## 基线和范围

- 设备原安装：`com.hyperboom`，0.6.2 / versionCode 119。
- 与设备匹配的源码：`/workspace/HyperBoom-0.5.1-src`；旧 `/workspace/HyperBoom` 是 0.5.8，不作为本次修改目标。
- 新版本：0.6.3 / versionCode 120。
- 模型来源：用户的 `Download/ppocr6_small_android_20261103-040207/`；原始文件未改。
- 仅替换截图 OCR 本地引擎。LSP、root 节点树、微信传送门路由、裁剪区域、密码框/跨窗口拒绝、浮层/识别球动画均保留。
- PP-OCRv6 small 本地先尝试；0.6.4 起删除系统服务兜底，只使用离线 PP-OCRv6 small。

## 模型与文档核对

四个原始模型/YAML 文件均通过用户 `SHA256SUMS.txt`。

接入以 ONNX 实际元数据及 YAML 为准，修正文档的下列问题：

1. rec 输出 `[N,T,18710]`，不是 18709。CTC class 0 为 blank，class 1..18708 对应 YAML 的 18708 个字符，class 18709 为 SDK 补的 ASCII 空格。
2. rec 最后节点是 `Softmax`，输出已经是概率；置信度不能再 softmax 一次。
3. 用户 `rec_dict.txt` 的第 7 项是两个单引号，YAML 解析后应为一个。已从原 YAML 重新生成字典，索引和其他字符保持不变。
4. det 默认短边策略的伪公式与文字相互矛盾。实际采用短边 <64 才放大，高清图先限制长边 960，再向上对齐 32，坐标按真实输入/输出尺寸还原。
5. rec 输入 BGR，高 48、宽动态且对齐 8；归一化 `pixel/127.5-1`，右侧填充归一化零。

det/rec 输入均为 `x`，输出均为 `fetch_name_0`。det 参数为 0.2 / 0.45 / 1.4 / 3000，不沿用 v5 默认值。

## 实现

- `PpOcr.kt`：后台/可取消入口，Mutex 串行处理，懒加载两个 Session；模型首次复制到应用 `files/ppocr/v6_small/`，校验 SHA256；之后复用。
- `PpOcrEngine.kt`：BGR/NCHW 前处理、检测、四点透视裁剪、竖排旋转、CTC 识别，返回文字、置信度和 Bitmap 坐标系的行框。
- `PpOcrMath.kt`：32/8 对齐、8 连通轮廓、凸包最小面积矩形、DB 框内均值和 A*r/P 外扩、18710 类解码。
- DB 的最终输出为最小面积矩形 quad；对矩形外扩后的最小包围矩形，用四边平移 A*r/P 实现，不引入额外 OpenCV native 包。
- CTC 概率批量复制到 FloatArray 再求 argmax，避免 Android DirectFloatBuffer 逐元素 native 访问。
- `OcrCapture.kt`：改为 PP-OCRv6 本地优先，只保留 PP-OCRv6；保留并加强行框、裁剪原点与安全检查。
- 删除 `MlKitOcr.kt`、ML Kit 依赖和相关 R8 keep 规则；关于页说明同步更新。
- ORT 1.21.1 CPU，每个 Session intra-op=2、inter-op=1；只保留 arm64-v8a；不用 NNAPI/联网/额外轮询或帧循环。
- 官方 ORT AAR 的 SHA256：`30e594a4b9246fe3ca25768570e90f71e6d33ceb7b7dd72f92dcd7c267611d3f`。
- 为避免镜像首次拉取超时，已随源码固定在 `vendor/maven/`，Gradle exclusiveContent 只将 ORT 定向到这里；依赖坐标仍为 `com.microsoft.onnxruntime:onnxruntime-android:1.21.1`。
- 未修改 SDK、aidl、gradle wrapper 或无关参考项目。

## 验证

- JVM：`PpOcrMathTest` 18 项 + `PpOcrIntegrationContractTest` 7 项，共 25 项，通过。
- 模型原文件、APK 内模型/字典逐字节核对；仅 arm64 native；ML Kit 模型资源不存在。
- 新包签名证书与原安装包一致。
- Android 原生推理：840×440 五行中英文生成图、20 次重复、白色空白图、深色图、7° 旋转图。
- 自测只生成 Bitmap，不截当前屏幕、不启动 Activity/浮层，不通过 Shell 操作 GUI。
- `PpOcrProbeMain` 是 root app_process 的独立 CLI 入口，字体加载只在那里做。API 36+ 的普通应用禁用该字体私有方法；此入口在 root 独立进程验证，不由 Activity/Service 调用，局部标注说明。
- ORT 1.21.1 在 Android 17 独立 app_process 正常退出时有 linker/TLS 析构冲突。CLI 在关闭两个 Session 后使用 Runtime.halt，正常退出码已实测为 0；真实应用不调用该入口/退出逻辑。
- 最终 APK：54,794,022 字节（52.25 MiB），CRC 全部通过，两个模型为 ZIP_STORED，仅 arm64 native。
- APK SHA256：`ae20b751a58abd058b20e5a9b4e72d2f5f3e24a821f78534df286a319376a27d`；已安装 base.apk 与下载包逐字节校验摘要一致。
- 已安装并读回确认：`com.hyperboom` 0.6.3 / versionCode 120。签名与 0.6.2 相同。
- 最终原生自测退出码为 0，20 次输出一致；模型 Session 初始化 138ms（不含应用首次模型复制），首轮推理 863ms，五行合成图 P90 775ms。
- 已只读核对 LSPosed：模块仍启用，apk_path 自动更新为新安装 base.apk，无需改动作用域/配置。
- Android 17 的 system_server 不能直接读 FUSE 下载目录中的 APK；安装使用 `/data/local/tmp/` 的临时副本，未关闭 SELinux或改变保护策略。
- 源码交付包排除 build/.gradle/validation/local.properties/签名密钥；原工程的 `hyperboom.jks` 未改，重编译时使用自己的原签名配置。

## 边界

- 不把合成图成绩当成真实微信/游戏识别率；实际长按取词需用户复测。
- 标点仍可能被模型漏掉（样例单引号未识别），字典修正保证映射正确，不保证 OCR 每字都正确。
- 冷启动会有一次模型复制和 Session 初始化耗时；只做按需推理，未添加常驻预热/轮询。
- 模型计算量/识别速度与 ML Kit 不同，不能凭文档承诺固定 100ms 或更低耗电。

## 回滚和交付

- 原 APK 与源码备份：`/sdcard/Download/HyperBoom-before-PP-OCRv6-20261103/`。
- 目标 APK：`/sdcard/Download/HyperBoom-0.6.3-PP-OCRv6.apk`。
- 测试结果：`/sdcard/Download/HyperBoom-PP-OCRv6-validation-20261103/`。
- 正确构建目录为最新源码目录，任务仍为 `:app:assembleRelease --no-daemon --console=plain`；不从旧 0.5.8 工程出包。
