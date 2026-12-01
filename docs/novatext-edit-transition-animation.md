# NovaText 编辑模式转场动画 · 转投材料（供 HyperBoom 复刻用）

来源：`/root/workspace/bigbang-nova`（CashewTeam/BigBang_NovaText）
完整实现说明文档：`bigbang-nova/docs/edit-mode-transition-animation.md`
投递目标：`/root/workspace/hyperboom`，文本编辑页动效复刻

本文件只搬运"动画机制本身"以及**逐条能落到 HyperBoom 现有代码上的结论**，不重复产品规格。

---

## 一、结论：这套动画不是 clip-reveal

NovaText 里**没有**用 `clipRect` / `Reveal` / 遮罩去实现"从上下边缘展开"。

它是：**一张居中浮板同时插值 6 个几何量**，宽度本来就满屏不变，只有高度在长，而浮板 `Alignment.Center` 居中，
于是上下两条边对称向外推；再叠上 `cornerRadius 30dp → 0` 和 `offsetY 10dp → 0`，观感才是"卡片沿上下摊平成满屏"。

对 HyperBoom 的直接影响：**入场不需要引入 clip / reveal 组件**，用 `animateFloatAsState` 驱动面板高度/圆角/偏移即可。
`EditGhostOverlay` 只需要承担"旧布局整层淡出"，不需要承担几何遮罩。

---

## 二、NovaText 的 6 个被插值的值

统一规格：`tween<Dp>(durationMillis = 300, easing = FastOutSlowInEasing)`

| 值 | 普通态 | 编辑态 |
| --- | --- | --- |
| 面板高度 | 屏高 − 72dp − 56dp | 屏高 |
| 面板纵向偏移 | 10dp | 0dp |
| 面板圆角 | 30dp | 0dp |
| 工具条内容高 | 52dp | 48dp |
| 工具条水平内边距 | 14dp | 12dp |
| 底部 inset | 系统导航栏 | `max(系统栏, 输入法)` |

落到修饰符上（`BoomActivity.kt:1007-1029`）：

```kotlin
FloatingPanel(
    width = panelMetrics.width,
    height = panelHeight,          // animateDpAsState
    fillMax = false,
    modifier = Modifier
        .align(Alignment.Center)
        .offset(y = panelOffsetY)  // animateDpAsState
        .graphicsLayer { alpha = enterProgress; scaleX = panelScale; scaleY = panelScale }
    shape = RoundedCornerShape(panelCornerRadius),  // animateDpAsState
)
```

`fillMax = false` 让面板走 `requiredWidth/requiredHeight` 而不是 `fillMaxSize()`；一旦用 `fillMax`，
切换那一刻尺寸会直接跳到终值，工具条高度动画被完全吞掉。

---

## 三、三处"不重排、不抖动"的关键处理

1. **`fillMax = false`**（上面已说明）。本条对 HyperBoom 同样适用：面板尺寸参与动画，就不能同时被 `fillMaxSize` 接管。
2. **正文区 `clipToBounds()`**：词块层按编辑态终态高度测量，动画早期面板比它矮，超出部分被裁掉，
   形成"从中间向上下露出来"的过程。
3. **内容层一次性按终态高度测量**：`Modifier.height(targetLegacyViewportHeight)`，动画中间态不重算词块树，
   只让外层裁剪窗口变大，避免每帧重新测量整篇词块。

第 3 条是长文本不卡的关键。HyperBoom 的 `ChipGhostSeed` / `snapshotChips()` 如果在动画期间随面板高度重算，
就会出现逐帧 `FlowRow` 重排 —— 这是最可能造成 23.7fps 录屏对不上的原因。

阴影也要走 GPU：`graphicsLayer { shadowElevation = 16.dp.toPx() }`，不要用 `Surface.shadowElevation`，
否则每个中间高度都会重建一张阴影位图。

---

## 四、时长与缓动速查（NovaText 实测值）

| 动画 | 时长 | 缓动 |
| --- | --- | --- |
| 面板几何（高/圆角/偏移/工具条） | 300ms | `FastOutSlowInEasing` |
| 面板入场 scale + alpha | 260ms | `FastOutSlowInEasing` |
| 遮罩淡入 | 220ms | `FastOutSlowInEasing` |
| 工具条图标滑入 | 300ms，位移 1/3 宽 | `FastOutSlowInEasing` |
| 工具条图标滑出 | 240ms，位移 −1/3 宽 | `FastOutSlowInEasing` |
| 工具条图标淡入 / 淡出 | 180ms / 160ms | — |
| legacy 内容层淡入 | 300ms | `DecelerateInterpolator(1.5f)` |
| 旧布局 ghost 淡出 | 220ms | `DecelerateInterpolator(1.5f)` |
| 词块 FLIP 位移 | 300ms | `DecelerateInterpolator(1.5f)` |

HyperBoom `docs/edit-ui-progress.md` 里逐帧量出的"残影 220ms 淡出 + 内容 300ms 淡入 + 逐字卡收缩 300ms
`DecelerateInterpolator(1.5f)`"，与上表**完全吻合** —— 说明那边复刻的正是 NovaText 这一套，不需要再另找别的基准。

---

## 五、legacy 词块层的 FLIP（HyperBoom `EditGhostOverlay` 应对齐的部分）

NovaText 的 `BoomChipPage.animateModeTransition()`（`BoomChipPage.java:2976`）：

1. **First**：切换前记录每个旧词块的字符区间与 `(row.getX() + child.getX(), row.getY() + child.getY())`，
   并把整块内容 `draw()` 成一张 Bitmap。
2. 旧布局 Bitmap 作为 ghost 叠加。
3. **Invert**：新布局 `onPreDraw` 里按字符区间重叠找旧来源，把新词块 `translationX/Y` 置为"旧位置 − 新位置"。
4. **Play**：`chip.animate().translationX(0).translationY(0)`，300ms + `DecelerateInterpolator(1.5f)`。
5. 内容层整体 `alpha 0 → 1`（300ms），ghost `alpha 1 → 0`（220ms）后回收 Bitmap。

### 三条必须保留的教训

- **位移必须映射到内容层自己的坐标系**（`row.getX() + chip.getX()`），不能用屏幕坐标。
  该动画与面板的整屏缩放同时进行，屏幕坐标会让位移被缩放放大，出现大幅偏移甚至飞出屏幕。
- **透明度只给整层，不给单个 chip**。单独淡 `TextView` 会让高亮 9-patch 背景先于深色字浮现，
  出现几帧"亮块"。HyperBoom 里对应的就是"残影只做整层淡出"—— `edit-ui-progress.md` 第 55 行已经这么修过，结论正确。
- **屏幕外的行直接归位，不建动画对象**。长文本下避免创建数百个 render-thread animator。

新旧词块匹配用**前向游标**（`originIndex` 单调递增）而非双重循环，两边布局都按源码偏移有序，长文档下是 O(n)。

---

## 六、工具条 / 图标的次级动画

NovaText 用 `AnimatedContent`：

```kotlin
val direction = if (targetState) 1 else -1
(slideInHorizontally(tween(300, FastOutSlowInEasing)) { direction * it / 3 } + fadeIn(tween(180)))
    .togetherWith(
        slideOutHorizontally(tween(240, FastOutSlowInEasing)) { -direction * it / 3 } + fadeOut(tween(160))
    )
    .using(SizeTransform(clip = false))
```

- 位移只有容器宽度的 **1/3**，配淡入淡出，观感是"图标换班"，不是整页推拉。
- `clip = false` 让 `AnimatedContent` 不自行裁切，否则图标滑到一半会被切头。
- 字号（20sp → 18sp）、图标间距（8dp → 12dp/11dp）是瞬时切换，**不做补间**。

---

## 七、面板首次入场

`enterProgress`：260ms，`FastOutSlowIn`，同时驱动 `alpha` 与 `scale 0.84 → 1`。
`transformOrigin` 由面板 bounds 与**启动触点坐标**算出，所以面板从手指按压点撑开；触点无效时回退 `TransformOrigin.Center`。
`panelVisible` 在 `LaunchedEffect(Unit)` 里置 true，保证首帧按 0 渲染再播放，不会闪一帧满透明度。

---

## 八、HyperBoom 侧的已知缺口与本材料的对应

来自 `hyperboom/docs/edit-ui-progress.md` 的"未完成"清单：

| HyperBoom 未决项 | 本材料的对应结论 |
| --- | --- |
| 第 89 行：退出编辑"上边缘上移"式收缩未校准 | NovaText 的退出走的是**同一组几何量的反向插值**（高度→非全屏值、圆角→30dp、offsetY→10dp），不是"上边缘上移"。方向不对称的根因是**退出要等后台分词完成后才切 `editMode`**，动画起点被推迟；如果 HyperBoom 复刻后退出明显晚于按下，先查这一点，再查缓动。 |
| 第 98 行：按 0.6–1.05s 折叠帧校准退出动效 | 反向量应复用**同一张表**的时长（300ms 几何 + 300ms 内容 / 220ms 残影）；NovaText 没有为退出单独设计一套节奏。若录屏折叠明显短于 300ms，说明原版退出另有实现，需以帧为准而不是照抄 NovaText。 |
| 第 88 行：选中态过渡 180ms 未量化 | 本材料无法提供：NovaText 的选区背景不走 `animateModeTransition`，是 `BoomActionHandler` 实时重算，没有可对齐的定值。 |
| 逐字卡定宽 18.5dp 未验证 | 本材料无法提供：属于排版度量，不属于转场动画。 |
| 按键图标手绘矢量 | 本材料无法提供：图标是位图资源，不在动画逻辑内。 |

**其中第 89 行与本材料关系最紧**：NovaText 的退出动画本身就有"等分词"的延迟缺陷（详见实现文档第 9 节），
复刻时不要把这条延迟当成原版设计照搬。

---

## 九、可直接拿去改的参数清单

如果只想要"最小改动对齐 NovaText 节奏"，需要保证：

- [ ] 面板高度 / 圆角 / 纵向偏移 / 工具条高度 共用**一条** `tween(300, FastOutSlowIn)`，不要各自不同时长
- [ ] 面板尺寸走 `required*`，不要走 `fillMaxSize()`
- [ ] 正文区 `clipToBounds()`，内容按终态高度测量，动画期间不重排 `FlowRow`
- [ ] 残影只做整层淡出，220ms，`DecelerateInterpolator(1.5f)`
- [ ] 内容层整层淡入，300ms，`DecelerateInterpolator(1.5f)`
- [ ] 新词块位移锚到"旧词块的字符区间"，坐标系是内容层本地坐标，不是屏幕坐标
- [ ] 屏幕外词块直接归位，不建动画对象
- [ ] 工具条图标滑切位移 1/3 宽 + 淡入淡出，`clip = false`
- [ ] 阴影走 `graphicsLayer.shadowElevation`，不走 `Surface.shadowElevation`
