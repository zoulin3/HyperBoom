# 文本编辑页前端复刻：目标与进度

更新时间：2026-11-25 20:02（Asia/Shanghai）

## 用户目标

修改 HyperBoom 的文本编辑页面。以 `/sdcard/DCIM/ScreenRecorder/Screenrecorder-2026-11-25-13-25-43-111.mp4`
为唯一视觉基准，**逐帧**分析，复现布局、按键、光标与动效；先做前端，后端功能后续再做。
项目 `/root/workspace/hyperboom`，包名 `com.hyperboom`。参考源码（只读）：`/root/workspace/bigbang-nova`。

## 本轮已完成（2026-11-25 17:00–17:35）

### 1. 逐帧取证

- 视频参数：HEVC，1280×2772，647 帧，0–26.69s，帧间隔 0.040–0.047s（≈23.7fps）。
- 全帧联系表 `/tmp/hb-original-01..13.jpg`（无 fps 重采样），已与旧 `/tmp/hb-sheet-*.jpg` 做 sha256 比对，**完全一致**，此前核对结论有效。
- 关键帧原分辨率裁切与像素测量（见下表）。

### 2. 实测几何（1280px 宽 / 2.75px per dp）

| 元素 | 视频测量 | 换算 | 实现 |
|---|---|---|---|
| 顶部栏高 | 78–178px | 36dp | `EditMetrics.TopBarHeight` |
| 内容区底色 | RGB 243 | — | `EditColors.Panel` |
| 词块高 | 91px | 33dp | `ChipHeight` |
| 词块宽 / 间距 | 54px / 13–14px | 19.6dp / 5dp | `ChipMinWidth` / FlowRow gap |
| 首行距顶部栏 | 118px | 43dp | `BoardTopPadding` = 44dp |
| 动作键直径 | 94px | 34.2dp | `KeyDiameter` = 34dp |
| 键中心步进 | 144px | 52.4dp | `KeyStep` = 52dp |
| 选中行灰底 | x 32–1252，y 597–774，RGB(215,221,225)，圆角 16px | 11dp 内缩 / 64dp 高 / 6dp 圆角 | `RowHighlight*` |
| 选区五键 | 圆心 x=117/261/405/549/693，圆心 y=549 | 左内缩 26dp、间距 18dp | `ActionRow*` / `ActionGap` |
| 光标白杆 | 47×109dp，顶比词块顶高 5dp | — | `HandleProtrusion` + `belowTop = shownBottom - h + protrusion` |
| 蓝色插入条 | 20×47px | 7×17px → 7dp×20dp | `BlinkWidth/Height` |
| 底栏高 | 175px（含手势区） | 47dp | `BottomBarHeight` |

### 3. 动效实测

| 时间 | 现象 |
|---|---|
| 9.36s | 普通模式：整词语块 + 五键工具条 |
| 9.42s | 编辑页浮现，逐字小卡出现在**原词块的横向区间内**（"lets" 由 4 字宽缩成 4 张 22px 卡） |
| 9.48–9.60s | 小卡持续收缩到位，旧布局残影同时淡出，五键与新四键交叠 |
| 10.0s 之后 | 稳定态：33dp 卡片 + 光标条 + 空格/标点/删除/换行四键 |

结论：进场 = 旧布局残影淡出（220ms）+ 内容层淡入（300ms）+ 每个新词块"从所属旧词块位置与尺寸收缩"
（DecelerateInterpolator(1.5f)，300ms），与 `BoomChipPage.animateModeTransition` 完全一致。

### 4. 代码改动

- `app/src/main/kotlin/com/hyperboom/ui/overlay/BoomEditPanel.kt`：按上表重写。顶部栏（返回/关闭/大爆炸/标记/分享）、
  逐字 FlowRow、选中整行灰底、选区五键、浮动光标条（`cursorHandleSlot` / `cursorControlsLeft` 逐行移植
  `BigCursorView`）、底部撤销/重做/键盘、按键 0.92/70ms·120ms 按压、光标 150ms Decelerate(1.5f)。
- `ChipGhostSeed.kt`：新增 `start` / `end` 字符区间 + `coversOffset`。
- `TextPanel.kt`：`snapshotChips()` 带上 `tile.start/end`。
- `EditGhostOverlay.kt`：残影只做整层 220ms 淡出（去掉凭空想象的"缩小到 0.96 / 飘散"），逐字卡尺寸改用 px 换算。
- `BoomOverlayContent.kt`：把 `ghosts` 传给编辑面板，供入场收缩取锚点。
- 新增测试：`EditCursorRailGeometryTest`（槽位/手柄归位/实测尺寸/时长/锚点）、
  `EditPageOffscreenRenderer` + `EditPageRenderTest`（离屏渲染 PNG）。

### 5. 验证

- `./build.sh verify`：**BUILD SUCCESSFUL**，861+ 用例全绿（含新增几何与锚点用例）。
- 离屏渲染产出 `app/build/boom-render/edit-stable.png`、`edit-selection.png`、`edit-entry-p0.png`、
  `edit-entry-p50.png`，已人工比对：33dp 卡、34dp 圆键、64dp 灰底、五键位置与视频一致。

### 6. 配色统一到大爆炸（用户要求）

用户明确要求：选中文字、底框、颜色一律复用大爆炸页面，否则两个页面违和。已执行：

- 词块底 → `BoomColors.tileBg`（白 / 深色 #313C48），描边 → `BoomColors.tileBorder`
- 标点词块 → `BoomColors.tileBgPunct` + `BoomColors.textPunct`（与选词页一致）
- 选中 → `BoomColors.highlight` / `BoomColors.textSelected`（跟随设置里的「深蓝 / 青瓷」方案）
- 整行灰底 → `BoomColors.rowHighlight`（accent 12% 透叠）
- 正文 → `BoomColors.textNormal`，面板 → `panelTop` / `panelBottom`，分隔线 → `BoomColors.divider`，次要文字 → `textSecondary`
- 光标条蓝色 → `SelectionPalette.accent`（与选中底同色系）
- 仅保留两个大爆炸没有对应语义的实色：深色圆键 #2B2D31、删除键 #E84960

### 7. 编译

- `./build.sh verify`：BUILD SUCCESSFUL，867 用例全绿。
- `gradle :app:assembleDebug --offline`：成功，产物 `app/build/outputs/apk/debug/app-debug.apk`（55.8MB，17:51）。


## 转场与状态栏两个根因（2026-11-25 20:00 定位）

### 根因一：状态栏区域透明 —— 窗口被裁到状态栏之下

`BoomOverlayController.kt` 建窗口时曾写：

```kotlin
fitInsetsTypes = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
```

意思是"窗口躲开状态栏/刘海"。于是窗口从状态栏下沿才开始，
编辑态面板即使铺满整块"窗口"也顶不到屏幕最顶端 —— 状态栏那一条永远透出下层
应用/桌面的颜色。与面板背景色、Compose 布局、圆角都无关。

修法：`fitInsetsTypes = 0`，窗口从 y=0 铺满整屏（保留
`LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS`）。满屏面板的白底直接垫到状态栏图标下面。
触摸不受影响（`NOT_TOUCH_MODAL` 与手势区逻辑和 inset 无关）。

### 根因二：编辑态几何动画被两层父级缩放吃掉

按 `bigbang-nova/docs/edit-mode-transition-animation.md`，编辑态转场是**一张居中浮板
插值几何量**（高度 窗口高−128dp → 满屏、圆角 30dp → 0、offsetY 10dp → 0，
300ms / FastOutSlowIn），不是 clip-reveal。已按此在 `PanelScaffold` 实现
`isEditMode` + `editProgress`。

但改完仍"一帧直接过去"，原因是有两层父级把它盖住：

1. `PanelScaffold` 内部 `graphicsLayer { scale = 0.05+0.95*closeProgress; alpha = closeProgress }`
   —— 这是首次入场/退场用的；编辑态在同一实例上，父层恒定 1.0 时不参与几何变化，
   视觉上看不出伸缩。改为编辑态恒 1。
2. `BoomOverlayContent` 外层 `panelReveal`（200ms，scale 0.90→1、alpha 0→1）
   —— 首次弹窗入场用，把内部几何插值整体又缩放了一遍。改为编辑态恒 1、不平移。

现在编辑态动效只有一条通道：`PanelScaffold` 的几何插值。

### 仍待处理

- 顶栏/底栏图标按文档 §5 应用 `AnimatedContent` 横向滑切（位移 1/3 宽、
  300ms/240ms、`clip = false`），当前是硬切。
- 退出编辑的几何反向插值与进入共用同一条 300ms 规格。

## 未完成 / 未验证（不要宣称完成）

- **尚未在真机/模拟器上渲染这段 Compose 并与录屏做像素叠加比对**；离屏渲染器是几何级复刻（圆键只画了圆与横线，
  图标形状仍是 `EditKeyGlyph` 里的近似矢量，需与 `boom_chips_all_*.png` 位图核对）。
- 按键图标仍是手绘矢量近似（空格/标点/删除标签/换行/双 V 手柄），未逐像素对齐原切图。
- 选中态的"拖柄选择 → 整行灰底"过渡时长（当前 180ms 淡入）未从视频量化。
- 退出编辑（面板向下收起为编辑条）的动效在 `BoomOverlayContent` 中仍是"上边缘上移"式收缩，未按最新逐帧结论校准。
  参考：NovaText 的退出是同一组几何量的反向插值（不是上边缘平移），且其"退出延迟"是等后台分词造成的缺陷，不要照搬 ——
  见 [novatext-edit-transition-animation.md](./novatext-edit-transition-animation.md) 第八节。
- 逐字卡的宽度目前是 `18.5dp` 定宽，未验证中文宽字/标点/换行的差异。
- 底部"撤销/重做/键盘"图标为手绘矢量，未与视频 2680px 行实测逐点比对。
- 未生成 release APK，按用户要求不自动安装。

## 下一步

1. 用离屏渲染 + 视频同帧做像素 diff，修正图标与间距残差。
2. 量化选区出现/消失的过渡时长，校准 180ms。
3. 按 0.6–1.05s 的折叠帧校准退出动效。
4. 全量 `./build.sh verify` 后再 `./build.sh` 出包，交付 `/sdcard/Download/DSH-Go/`。
