# 悬浮球改版：透明玻璃球

## 改了什么

| 文件 | 状态 | 说明 |
|---|---|---|
| `service/FloatingBallController.kt` | **重写** | 保留对外 API（`show/hide/destroy/showing`、`onBoomAt` 回调），内部换成阻尼跟手 + 弹簧回弹 + 帧循环 |
| `service/orb/OrbBallView.kt` | 新增 | 球体渲染：彩色光 / 玻璃体 / 白晕 / 高光 |
| `service/orb/OrbScrimView.kt` | 新增 | 全屏压暗 + 圆形挖洞 |
| `res/drawable/boom_ball.xml` | 已不再引用 | 可以删掉 |

`BoomRunService` 里的调用点**不需要改**，构造函数和回调签名完全一致。

---

## 视觉结构

```
压暗窗口（全屏、不接收触摸）      ← 必须先加，否则会盖住球
└── 圆形挖洞：球内不压暗

球窗口（102dp 见方、可触摸）
└── OrbBallView
    ├── 彩色光   1.56R 半径的环带，扫角渐变 + 径向 alpha 遮罩
    ├── 玻璃体   径向渐变，中心 34% 白，边缘 100% 白
    ├── 内发光   0.84R 起往内压亮，做玻璃厚度
    ├── 白描边   1dp
    └── 镜面高光 左上
```

---

## 参数在哪

全在 `FloatingBallController` 的 `companion object` 里：

| 常量 | 默认 | 作用 |
|---|---|---|
| `BALL_SIZE_DP` | 60f | 球直径。**透明球比实心球需要更大面积**，52dp 会显得太虚 |
| `WINDOW_RATIO` | 1.7f | 窗口 = 球 × 该值，多出来的空间给彩色光 |
| `TAU` | 0.070f | 跟手时间常数，越大越"重" |
| `OMEGA` / `ZETA` | 15f / 0.42f | 弹簧刚度（ω²=225）/ 阻尼比，ζ 越小越 Q 弹 |
| `STRETCH_MAX` | 0.16f | 最大拉伸 |
| `GROW` | 1.04f | 按下放大 |
| `BEAT_PERIOD` / `BEAT_AMP` | 0.85f / 0.018f | 呼吸周期 / 振幅 |
| `PRESS_DELAY_S` | 0.190f | 按住多久开始呼吸 |
| `DIM_TARGET` | 0.30f | 压暗浓度（只在按住时出现） |
| `GLOW_IDLE` / `GLOW_PRESS` | 0.74f / 1.0f | 彩色光强度 |

球心乳白浓度在 `OrbBallView.DEFAULT_MILKY`（0.34f），调到 0 就是纯透明玻璃。

---

## 几处非显然的实现决定

**1. 压暗窗口必须先加。**
同类型 overlay 窗口的层叠顺序 = 添加顺序，后加的在上。球先加、压暗后加的话，压暗会把球一起盖暗。

**2. 不用 `BlendMode.Clear` 挖洞，用 `clipOutPath`。**
Clear 需要全屏离屏层（1440×3200 的位图），`clipOutPath` 是硬件路径裁剪，便宜得多。

**3. Shader 只建一次。**
每帧 `RadialGradient(...)` 会重新分配对象并重新上传 GPU，是这类悬浮球掉帧最常见的原因。形变全部走 canvas 的 `rotate/scale`。

**4. 拖拽钳制的是「想去的位置」，不是结果。**
钳制结果会把速度清零，松手后就没有回弹了。

**5. 炸开时位置瞬移而不是走弹簧。**
松手瞬间球正压在炸开点上，无障碍遍历和截图 OCR 都会把球算进去（表现为"炸出来是球的圆圈"）。旧版是先把窗口挪走；新版回弹是弹簧，等它飘走太慢，所以 `instant = true` 直接落位。

**6. `step()` 里不要每帧查 `currentWindowMetrics`。**
那是跨进程调用。屏幕尺寸缓存在 `screenSize()` 里，只在 `show()` 和每次 `ACTION_DOWN` 刷新。

---

## 状态

- **未编译验证**：改动是在没有 Android SDK 的环境下写的，需要你本地 `./gradlew :app:assembleDebug` 过一遍。
- 已知需要留意：`Paint.blendMode`、`Canvas.clipOutPath` 都要求 API 26+，本项目 `minSdk = 34`，没问题。
- 帧循环在球静止且压暗淡完后会自己停掉（`stopLoop()`），不会常驻耗电。
