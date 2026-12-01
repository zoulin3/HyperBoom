# NovaText 编辑模式 · 实现分析

源码：`/root/workspace/bigbang-nova`（CashewTeam/BigBang_NovaText，二改版）
核心文件：`src/com/smartisanos/textboom/BoomChipPage.java`（4010 行）
原版 Smartisan 仓库（`packages_apps_BigBang`）**没有**编辑模式，已删除，本分析只针对 NovaText。

---

## 一、核心设计：透明 EditText 套在词块下面

这是整个编辑模式最关键的一条，也是最容易被做错的地方。

```java
/**
 * A transparent EditText keeps Android's normal IME input connection while
 * the visible text continues to be rendered as BigBang chips.
 */
private static final class EditorInputView extends EditText { ... }
```

**为什么不能直接给词块加输入能力**：词块是 `TextView`，Android 的输入法只认
`EditText.onCreateInputConnection()`。如果自己去伪造一个 `InputConnection`，就得实现
候选词、组词（composing text）、删除前后文、取光标上下文这一整套协议 —— 各家输入法
（搜狗、百度、Gboard）行为差异很大，自己写必然出问题。

**NovaText 的做法**：放一个**完全透明**的 `EditText` 在词块层下面，把它的
`InputConnection` 包一层 `InputConnectionWrapper`，把输入事件转发给自定义回调，
同时**可见的文本仍然由词块渲染**。

```
┌─────────────────────────────┐
│  词块层（可见）              │  ← 用户看到的
│  测试 同步 更新 ： 三角 …    │
├─────────────────────────────┤
│  EditorInputView（透明）     │  ← 吃输入法事件，看不见
│  存的是完整原始文本 + 光标   │
└─────────────────────────────┘
```

---

## 二、`EditorInputCallback` 七个回调

编辑器视图把所有输入动作抽象成 7 个回调，这是整个方案的接口边界：

| 回调 | 触发 | 语义 |
|---|---|---|
| `onInputDeleteBefore(count, inCodePoints)` | 退格 | 删光标前 N 个字符 |
| `onInputDeleteAfter(count, inCodePoints)` | forward delete | 删光标后 N 个 |
| `onInputDeleteSurrounding(before, after, inCodePoints, selStart)` | 选中后删除 | 删选区 |
| `onInputGetTextBeforeCursor(maxChars, selStart)` | 输入法取前文（联想/候选） | 返回光标前文本 |
| `onInputGetTextAfterCursor(maxChars, selEnd)` | 取后文 | 返回光标后文本 |
| `onInputGetExtractedText(selStart, selEnd)` | 输入法初始化 | 返回全文 + 选区 |
| `onInputEnter()` | 回车 | 插入换行 |
| `onInputSelectionChanged(start, end)` | 光标/选区变化 | 同步选区状态 |

**`inCodePoints` 很重要**：`deleteSurroundingTextInCodePoints` 是处理 emoji 和
中文标点的正确删除方式 —— 一个 emoji 是 2 个 char 但 1 个 code point。
按 char 删会把 emoji 砍成半个（变成乱码方块）。

---

## 三、编辑会话状态 `EditSessionState`

```java
public static final class EditSessionState implements Serializable {
    public final String originalText;      // 进入编辑时的原文
    public final String text;              // 当前编辑内容
    public final int cursorOffset;         // 光标位置
    public final int[][] selectedRanges;   // 选区（可多段）
    public final String[] undoHistory;     // 兼容旧版：纯文本历史
    public final String[] redoHistory;
    private final EditHistorySnapshot[] undoSnapshots;  // 新版：带光标的快照
    private final EditHistorySnapshot[] redoSnapshots;
}
```

三个设计点：

1. **`originalText` 单独存**：用于判断"有没有改过"（`hasEditTextChanged`），
   没改过就跳过重新分词，直接把原结果还回去。
2. **Undo/Redo 存"快照"而不是"文本"**：`EditHistorySnapshot` 同时记录文本和光标位置。
   只存文本的话，撤销后光标会跳到开头，体验很差。
3. **向后兼容**：`undoHistory`（纯 String 数组）保留，从旧会话反序列化时
   用 `snapshotsFromTextHistory()` 升级成快照。

---

## 四、编辑提交链路

```
用户按返回
  → requestExitEditMode()
  → exitEditMode()
      ├─ page.beginEditCommit()        锁定，禁止继续编辑
      ├─ text = page.editText          取当前文本
      ├─ if (text.isBlank())
      │     → commitEditMode(intArrayOf(-1))   分词器对空白无能为力，直接给空分词
      ├─ Thread { CppJiebaTokenizer.segment(text) }   ← 关键：分词在后台线程
      │     → runOnUiThread { commitEditMode(segment) }
      └─ 失败 → cancelEditCommit() + Toast「提交失败」
```

**三个并发保护**（都是踩过坑才会加的）：

1. `editTransitioning` 标志：防止连按返回键触发两次提交。
2. `editCommitRequest` 递增序号：后台分词回来时如果用户已经又按了一次返回，
   旧结果作废（`request != editCommitRequest` 就丢弃）。
3. `page.isEditMode` 双重检查：面板可能已经被关掉了，此时不能再写回。

**分词放在后台线程**是因为 jieba 分词大文本要几十到几百毫秒，在主线程做会卡 UI。

---

## 五、其他编辑相关能力

从 `BoomActivity.kt` 里对 `BoomChipPage` 的调用可以看出完整能力集：

```kotlin
onShowKeyboard = { boomChipPage?.showEditorKeyboard() },   // 手动弹键盘
onUndo = { boomChipPage?.undoEdit() },                     // 撤销
onRedo = { boomChipPage?.redoEdit() },                     // 重做
```

配合 `insertEditText(" ")` / `insertEditText("\n")` / `pasteEditText()`，
编辑模式下有：空格键、回车、粘贴、撤销、重做、手动唤起键盘。

---

## 六、移植到 HyperBoom 需要什么

我们的代码是 Kotlin + Compose 的悬浮窗，和 NovaText 的 Activity 结构不同，
但有两点是相通的：

### 6.1 可以直接照搬的（算法/数据结构）

- `EditSessionState` 的字段设计（原文 + 当前文本 + 光标 + 选区 + 快照历史）
- Undo/Redo 存快照而不是文本
- 提交链路的三个并发保护（`transitioning` / 请求序号 / isEditMode 二次检查）
- `inCodePoints` 的删除语义

### 6.2 需要重新设计的（因为架构不同）

| NovaText | HyperBoom 现状 | 移植要点 |
|---|---|---|
| `Activity` + `View` 树 | 悬浮窗 `Compose` | 悬浮窗没有 Activity，弹键盘要 `TYPE_APPLICATION_OVERLAY` 设 `FLAG_ALT_FOCUSABLE_IM` 或加一个透明 `Activity` |
| 透明 `EditText` 塞在布局里 | Compose 无 `EditText` | 用 `AndroidView` 包一个 `EditText`，或者加透明 `Activity` 承载输入法 |
| `CppJiebaTokenizer`（native） | 我们用节点树分词 | 提交后要重新分词，得接到现有分词逻辑上 |

### 6.3 最大的技术障碍：**悬浮窗拿不到输入法焦点**

这是必须先验证的一条。Android 上输入法只服务"有窗口焦点且可编辑"的窗口，
`TYPE_APPLICATION_OVERLAY` 默认 `FLAG_NOT_FOCUSABLE`，输入法根本不会出现。

两种解法：

**方案 A：加一个透明 Activity 承载输入**
- 点"编辑"→ 启动一个 `Theme.Translucent` 的 `Activity`
- 该 Activity 全屏透明、只放一个不可见的 `EditText`
- 悬浮窗保持显示，编辑内容变化通过回调同步
- 优点：输入法行为完全正常（就是普通 Activity）
- 缺点：多一个 Activity 生命周期要管，返回键要先给 Activity

**方案 B：悬浮窗自己变成可聚焦**
- 去掉 `FLAG_NOT_FOCUSABLE`，加 `FLAG_ALT_FOCUSABLE_IM`
- 优点：不引入 Activity
- 缺点：窗口一聚焦就会吃掉所有触摸事件，用户没法再操作下面的应用；
  而且部分 ROM 对 overlay 窗口的 IME 支持不稳定

**我建议方案 A** —— 和你现有 `ClipboardActivity` 那套思路一致，那个坑我们踩过。

---

## 七、下一步

在动手之前需要确认：

1. **编辑入口**：是加一个"编辑"按钮（工具栏里），还是双击词块进入编辑？
2. **编辑粒度**：整段文字一起编辑（NovaText 的做法），还是只编辑单个词块？
3. **编辑后是否重新分词**：改了字之后要重新切词，这需要接到我们现有的分词逻辑上。

这三条定了我就能开工。
