# HyperBoom 0.6.5：QQ/微信传送门分流交付记录

## 当前结果

- 已编译 release 并安装：`com.hyperboom`，versionName 0.6.5，versionCode 122。
- APK：`Download/HyperBoom-0.6.5-QQ-WeChat-portal.apk`，54,810,406 字节（约 52.27 MiB）。
- SHA-256：`810f9a4ab481f525adcee58b83932142d96e3d709ea777815efdd877c4bf9537`。下载包与已安装 base.apk 摘要一致。
- LSPosed 仍启用，系统自动更新模块路径；作用域仍为 system + com.miui.contentextension，没有修改用户作用域。
- 已重新启动 HyperBoom 后台服务及传送门服务。未重启微信/QQ、未重启手机。

## 本次实现

1. 原生传送门允许来源扩为微信 + QQ，不是给 QQ 额外注入整套宿主钩子。
2. 捕获点提前至原生 onPickText/onPickImage，避免仅在 startPick*Task 后读取、被原生展示配置按位置过滤的问题。
3. 同一次手势优先匹配内容矩形；正文两端不因第一触点偏差而切换到 OCR。矩形外的相邻图片不能靠 120px 距离容差偷用正文。
4. 微信/QQ 的节点为空、Canvas、SurfaceView 或普通 OTHER 区域不再自动 OCR。只有具体图片控件或传送门给出的图片证据才允许 PP-OCRv6。
5. 原生结果晚到时使用有界事件等待，最多 650ms；没有轮询和空闲常驻任务。最多暂存四条信号，按来源、时效和手势匹配。
6. 传送门文字也必须通过 root 的键盘、黑名单、按住说话及密码区域拒绝，不能通过缓存制造成功结果绕过保护。
7. 图片只传区域证据，不复制或回收传送门持有的 Bitmap，不下载 imgUrl；仍走服务端安全裁剪、离线 PP-OCRv6。
8. TouchDaemon 与 OrbOverlayLayer 源码相对 0.6.4 未改；本次没有增加识别球帧循环。未进行耗电实测，不能据此声称耗电百分比不变。

## 已验证与未验证

- 171 项 JVM 实际策略及接线契约测试全部通过。
- 17 项 Android 合成原生 Bundle/反射格式测试通过；这不是模拟成功点击，也不是微信/QQ 真实长按验收。
- 最终 APK 上的 PP-OCR 合成图片实测通过：三次重复、空白图、暗底、旋转图与图片/元数据分流；五行合成图 P90 709ms，不代表真实页面识别耗时。
- 安装后的实际应用日志已见一次微信 NativePortal 暂存及 WECHAT_PORTAL/TEXT 成功，确认新传送门链路实际产出过结果。
- QQ 的真实长按、朋友圈所有位置、不同图片控件仍未逐项验收。传送门未给出文字时不会偷偷改成 OCR，而会返回没有识别结果。
- APK CRC、签名、原模型摘要、仅 arm64 native、16KiB native 对齐均已核验。

## 按住说话 / 长按加速

完整通用规避方案另见 Download/HyperBoom-长按控件规避方案.md。此轮只保证既有拒绝不被新传送门/OCR绕过，没有实施新的语音/倍速分类器。
