package com.hyperboom.ui.overlay

import android.graphics.Rect
import androidx.compose.runtime.mutableStateOf
import com.hyperboom.capture.CaptureResult
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 浮层的生命周期状态。
 *
 * ## 三段式
 * 长按判定 → **圆圈光效**（触点处旋转的光环，对应原版 boom_loop + boom_light）
 * → **词块面板**展开 → 关闭时**收回触点**再销毁。
 *
 * ## 为什么要单独一个 "closing" 状态
 * 之前关闭是直接把窗口 `GONE`，视觉上"啪"一下就没了，返回手势也没有回程。
 * 现在先播 220ms 的收缩动画（缩回当初长按的位置），动画结束才真正隐藏窗口，
 * 这样返回手势和点关闭按钮都是同一条退场路径。
 */
class OverlayHostState {

    private val _visibleFlow = MutableStateFlow(false)
    val visibleFlow: StateFlow<Boolean> = _visibleFlow.asStateFlow()

    /** false = 圆圈阶段；true = 面板展开阶段。 */
    private val _expandedFlow = MutableStateFlow(false)
    val expandedFlow: StateFlow<Boolean> = _expandedFlow.asStateFlow()

    /** true = 正在播退场动画（缩回触点）。 */
    private val _closingFlow = MutableStateFlow(false)
    val closingFlow: StateFlow<Boolean> = _closingFlow.asStateFlow()

    private val _payloadFlow = MutableStateFlow<OverlayPayload?>(null)
    val payloadFlow: StateFlow<OverlayPayload?> = _payloadFlow.asStateFlow()

    var selection = mutableStateOf<Rect?>(null)

    /**
     * 词块面板当前选中的词块下标。
     *
     * ## 为什么提到这里
     * 返回键要"先取消选中、再退出"。选中状态原本是 TextPanel 的
     * 局部 `remember`，控制器根本拿不到，也就没法判断"现在该不该只取消选中"。
     * 提上来之后控制器能直接读写它。
     *
     * 用 Set 的引用变化驱动重组（每次都是新 Set，Compose 能正确比较）。
     */
    private val _chipSelection = MutableStateFlow<Set<Int>>(emptySet())
    val chipSelection: StateFlow<Set<Int>> = _chipSelection.asStateFlow()

    fun updateChipSelection(selected: Set<Int>) {
        if (_chipSelection.value != selected) _chipSelection.value = selected
    }

    /**
     * 「还原拆词」请求信号。
     *
     * ## 为什么返回键要能触发还原
     *
     * 用户要求：斩词（分词）之后，如果按下返回手势，也要把词还原回去。
     *
     * 但词块表在 Compose 内部（TextPanel 的 state）活着，控制器拿不到，
     * 硬把它搬上来会破坏现有的受控/非受控双模式。
     * 所以这里只发一个**递增计数**当信号：
     * 面板用 LaunchedEffect 监听计数变化，一变就执行一次还原。
     *
     * 用计数而不是 Boolean，是因为连续两次返回必须能触发两次；
     * 布尔值第二次不会再“变化”，事件就丢了。
     */
    private val _restoreSplitSignal = MutableStateFlow(0)
    val restoreSplitSignal: StateFlow<Int> = _restoreSplitSignal.asStateFlow()

    fun requestRestoreSplit() {
        _restoreSplitSignal.value = _restoreSplitSignal.value + 1
    }

    /**
     * 取消选中。返回 true 表示「确实有选中内容被清掉」。
     *
     * 返回键用它做分级判断：true = 只取消选中，false = 该退出浮层了。
     */
    fun clearSelection(): Boolean {
        val had = _chipSelection.value.isNotEmpty()
        if (had) _chipSelection.value = emptySet()
        return had
    }

    /**
     * 编辑模式会话。非 null = 正处在编辑页。
     *
     * ## 为什么会话放在这里而不是 TextPanel 内部
     *
     * 编辑页退出后要把改过的文本**回写**给选词页（重新分词、重排词块），
     * 返回键也要能"先退出编辑、再退出浮层"。
     * 这两件事都需要控制器看得见编辑状态 —— 放在面板内部就够不着了。
     *
     * 和 [chipSelection] 一样用 StateFlow 驱动重组，
     * 每次都是新对象，Compose 能正确比较。
     */
    private val _editSession = MutableStateFlow<EditSessionState?>(null)
    val editSession: StateFlow<EditSessionState?> = _editSession.asStateFlow()

    /**
     * 转场残影数据。
     *
     * 切编辑前由词块面板快照下来，动画播完清空。
     * 放在这里而不是面板内部，是因为切模式后词块面板本身已经不存在了。
     */
    private val _ghosts = MutableStateFlow<List<ChipGhostSeed>>(emptyList())
    val ghosts: StateFlow<List<ChipGhostSeed>> = _ghosts.asStateFlow()

    /**
     * 退场过渡是否正在进行。
     *
     * ## 为什么需要这个标志
     *
     * [endEdit] 会立刻把 `editSession` 置 null，编辑页分支当场被拆掉，
     * 退场动画**根本没有机会播** —— 用户看到的就是"啪一下跳回选词页"。
     *
     * 所以退出分两步：
     * 1. 把本标志置 true → 编辑页还留着，但开始播收起动画；
     * 2. 动画结束再调 [endEdit] 真正销毁会话。
     *
     * 置 true 期间 `editSession` 仍非 null，编辑页照常渲染，
     * 只是geometry 从"展开"倒放回"小卡片"。
     */
    private val _editExiting = MutableStateFlow(false)
    val editExiting: StateFlow<Boolean> = _editExiting.asStateFlow()

    fun markEditExiting() {
        if (_editSession.value != null) _editExiting.value = true
    }

    /**
     * 进入编辑。原文取自当前选词页的全文。
     *
     * 光标位置走 [EditTransition.initialCursor]（文本中点），
     * 显式传进去而不是依赖 `start` 的默认值 —— 两处各写一个隐式默认，
     * 以后改了一边忘了另一边就会出现"进编辑页光标位置不对劲"。
     */
    fun beginEdit(text: String) {
        _editExiting.value = false
        _editSession.value = EditSessionState.start(
            text,
            EditTransition.initialCursor(text.length),
        )
    }


    /** 记录词块快照（进场动画的起点）。 */
    fun captureGhosts(seeds: List<ChipGhostSeed>) {
        _ghosts.value = seeds
    }

    /**
     * 清掉残影。
     *
     * ## 2026-11-29 修正：不再在进场动画播完后立刻清空
     *
     * 用户要求退出时「复用进入时的飞入排版动画，反向飞回大爆炸」。
     * 那需要 ghosts 在**整个编辑会话期间**都保留 —— 它是退出动画的目标坐标。
     *
     * 旧实现是进场动画一结束就 `clearGhosts()`，
     * 退出时手上一份坐标都没有，只好让文字定格（用户看到的就是"突兀"）。
     *
     * 现在这份快照保留到 [endEdit] 真正销毁会话时才清。
     * 内存代价可以忽略：一屏词块最多几十条。
     */
    fun clearGhosts() {
        if (_ghosts.value.isNotEmpty()) _ghosts.value = emptyList()
    }

    fun updateEdit(next: EditSessionState) {
        _editSession.value = next
    }

    /**
     * 退出编辑。
     *
     * @return 改过的文本；没改过或本来就不在编辑态时返回 null
     *         —— 调用方据此决定要不要重新分词。
     */
    fun endEdit(): String? {
        val session = _editSession.value ?: return null
        _editSession.value = null
        _editExiting.value = false
        /*
         * 退出动画已经播完，这份快照不再需要 —— 在这里清掉。
         * 编辑期间必须保留它作为"飞回"的目标坐标，见 [clearGhosts] 注释。
         */
        _ghosts.value = emptyList()
        return if (session.isDirty) session.text else null
    }

    /**
     * 编辑结果回写：把改过的全文替换到当前结果里。
     *
     * ## 为什么要重新分词
     *
     * 编辑改的是**文本**，而选词页展示的是**词块**。
     * 文本变了之后，原来的词块下标全部失效 —— 不重新切词的话，
     * 用户回到选词页会看到一段和编辑结果对不上的旧词块。
     *
     * 这里只负责把文本更新进 payload；切词发生在选词页内部
     * （它会监听 payload.result.text 的变化重建词块表）。
     */
    fun commitEditedText(text: String) {
        val current = _payloadFlow.value as? OverlayPayload.Result ?: return
        if (current.result.text == text) return
        _payloadFlow.value = OverlayPayload.Result(
            current.result.copy(text = text, anchorOffset = -1, elapsedMs = 0L),
        )
        /* 编辑后旧的选中集合已经失效。 */
        _chipSelection.value = emptySet()
        /* 斩词状态同理。 */
        _splitActive.value = false
    }

    /**
     * 面板是否处在「被斩开但还没还原」的状态。
     *
     * 由面板在词块表变化时回报。
     * 返回键靠它决定：先还原、还是直接取消选中。
     */
    private val _splitActive = MutableStateFlow(false)
    val splitActive: StateFlow<Boolean> = _splitActive.asStateFlow()

    fun updateSplitActive(active: Boolean) {
        if (_splitActive.value != active) _splitActive.value = active
    }

    /**
     * 浮层窗口内容区在**屏幕**上的原点（px）。
     *
     * ## 为什么必须补偿
     * `TYPE_APPLICATION_OVERLAY` 窗口虽然带 FLAG_LAYOUT_NO_LIMITS，
     * 在 HyperOS 上仍被状态栏裁掉一段：`dumpsys window` 里
     * `frame=[0,152][1280,2772]`，即窗口内容从屏幕 y=152 才开始。
     * 而取词得到的触点、节点矩形都是**屏幕坐标**。
     * 若直接用屏幕坐标去 Compose 里定位，整体就会偏上 152px ——
     * 这正是"点中间、实际选中跑到上面"的原因。
     *
     * 所以这里存一次窗口原点，Compose 侧统一相减。
     * 它是**固定输入**（窗口不在动画中移动），不构成反馈环。
     */
    var windowOrigin = mutableStateOf(0 to 0)

    /** 内嵌搜索页状态；非 null 时面板整体切换成搜索视图。 */
    private val _searchFlow = MutableStateFlow<SearchState?>(null)
    val searchFlow: StateFlow<SearchState?> = _searchFlow.asStateFlow()

    fun openSearch(query: String, kind: Int, url: String) {
        _searchClosingFlow.value = false
        /*
         * 进搜索页前清空选中。
         *
         * 旧实现保留，退出搜索后回到词块页时那些下标还在，
         * 但此时 chips 可能已经因翻页换过一批 → 高亮框错位。
         * 顺手清掉也更符合直觉：搜索是对"当前选中文字"的消费动作。
         */
        _chipSelection.value = emptySet()
        _searchFlow.value = SearchState(query = query, kind = kind, url = url)
    }

    /** true = 搜索页正在播退场动画（退出搜索、回到词块页）。 */
    private val _searchClosingFlow = MutableStateFlow(false)
    val searchClosingFlow: StateFlow<Boolean> = _searchClosingFlow.asStateFlow()

    fun beginSearchClosing() {
        if (_searchFlow.value != null) _searchClosingFlow.value = true
    }

    fun closeSearch() {
        _searchFlow.value = null
        _searchClosingFlow.value = false
    }

    /**
     * 长按判定瞬间就占位的"待取词"锚点。
     *
     * 为什么需要：取词（无障碍遍历 + 可能的 OCR）要 100~600ms，
     * 如果等取完才画光晕，用户按下后有一段完全没反应的空白期，
     * 主观上就是"圆圈动画没出现"。所以先按触点画光晕，取到词后原地替换。
     */
    /**
     * 松手信号：每次松手 +1。
     *
     * ## 为什么必须是独立信号，不能用状态推导
     *
     * 松手时上层依次做 `present(result)`（pending=null）和 `expand()`
     * （expanded=true）。用 "pending!=null 还是 payload is Result && !expanded"
     * 这类条件去**推导**球该不该显示，结果会是：
     *
     *     pending 期间            → true（有球）
     *     present() 之后          → true（走 Result 分支，仍然有球）
     *     expand() 之后           → false
     *
     * 中间那段 true→true 说明"松手"在状态上根本没留下痕迹，
     * 球看不到这个事件，于是**松手后球不会立刻外扩**。
     *
     * 所以松手必须由**动作**直接触发一个计数器，而不是从状态反推。
     * 计数器只加不减，任何一次松手都一定是一次值变化，
     * Compose 的 `LaunchedEffect(counter)` 必定重跑。
     */
    private val _releaseTickFlow = MutableStateFlow(0)
    val releaseTickFlow: StateFlow<Int> = _releaseTickFlow.asStateFlow()

    private val _orbHoldingFlow = MutableStateFlow(false)
    val orbHoldingFlow: StateFlow<Boolean> = _orbHoldingFlow.asStateFlow()

    private val _orbReleaseFinishedTickFlow = MutableStateFlow(0)
    val orbReleaseFinishedTickFlow: StateFlow<Int> = _orbReleaseFinishedTickFlow.asStateFlow()

    // Explicit press identity survives UP arriving before the first composition/capture.
    private val _orbHoldTickFlow = MutableStateFlow(0)
    val orbHoldTickFlow: StateFlow<Int> = _orbHoldTickFlow.asStateFlow()

    // Do not mount the animation while its secure window is still waiting for the real image.
    private val _orbPresentationReadyFlow = MutableStateFlow(false)
    val orbPresentationReadyFlow: StateFlow<Boolean> = _orbPresentationReadyFlow.asStateFlow()
    fun setOrbPresentationReady(ready: Boolean) { _orbPresentationReadyFlow.value = ready }

    /*
     * ==================== 浮层内提示条 ====================
     *
     * 为什么要自绘而不是用系统 Toast：本应用是**前台服务 + 悬浮窗**，
     * HyperOS 会拦截来自后台/服务上下文的 Toast，用户经常压根看不到 ——
     * 「复制成功但没有任何反馈」就是这么来的。
     *
     * 这里用一个自增序号 + 文案驱动，Compose 侧按序号变化重播淡入淡出；
     * 用序号而不是布尔，是为了连续点两次复制也能各弹一次。
     */
    private val _toastFlow = MutableStateFlow<OverlayToast?>(null)
    val toastFlow: StateFlow<OverlayToast?> = _toastFlow.asStateFlow()

    fun showToast(message: String) {
        _toastFlow.value = OverlayToast(message, SystemClock.elapsedRealtime())
    }

    fun clearToast() { _toastFlow.value = null }
    private val _orbAnimationFlow = MutableStateFlow(OrbAnimationState())
    val orbAnimationFlow: StateFlow<OrbAnimationState> = _orbAnimationFlow.asStateFlow()

    private fun updateOrbAnimation(next: OrbAnimationState) {
        _orbHoldTickFlow.value = next.holdTick
        _releaseTickFlow.value = next.releaseTick
        _orbHoldingFlow.value = next.holding
        _orbReleaseFinishedTickFlow.value = next.completedReleaseTick
        // The renderer collects ONLY this atomic state, never mismatched flow edges.
        _orbAnimationFlow.value = next
    }

    fun beginOrbHold() = updateOrbAnimation(_orbAnimationFlow.value.beginHold())

    /** Physical UP is retained even before backdrop readiness / first composition. */
    fun signalRelease() = updateOrbAnimation(_orbAnimationFlow.value.release())

    fun markOrbReleaseFinished(tick: Int) = updateOrbAnimation(_orbAnimationFlow.value.complete(tick))

    fun stopOrbAnimation() = updateOrbAnimation(_orbAnimationFlow.value.stop())

    /** A missed acknowledgement must remove the actual renderer before expanding. */
    fun finishOrbReleaseFallback(tick: Int) {
        val current = _orbAnimationFlow.value
        if (current.releaseTick != tick) return
        updateOrbAnimation(current.complete(tick).stop())
    }

    private val _pendingFlow = MutableStateFlow<Pair<Float, Float>?>(null)
    val pendingFlow: StateFlow<Pair<Float, Float>?> = _pendingFlow.asStateFlow()

    /**
     * 球下方那块真实画面 —— 液态玻璃的折射源。
     *
     * ## 为什么需要单独一份
     *
     * 浮层是独立 Surface（`TYPE_APPLICATION_OVERLAY` + `FLAG_SECURE`），
     * 读不到宿主 App 的任何像素。球里要折射"下面的字"，就只能靠
     * root 截一张图搬进来。
     *
     * ## null 的含义
     *
     * 还没截到 / 截失败 / 用户关了液态折射 → 一律为 null。
     * 消费方**必须**能回退到 Canvas 玻璃观感，否则球就是一块白疙瘩。
     *
     * ## 为什么换图时主动 recycle 旧图
     *
     * 1280×2772 的 ARGB_8888 一张 14MB。每次长按换一张而不回收，
     * 连按几次就是几十兆，堆到 GC 才降 —— 那种卡顿比"球不折射"更烦人。
     */
    private val _orbBackdropFlow = MutableStateFlow<android.graphics.Bitmap?>(null)
    val orbBackdropFlow: StateFlow<android.graphics.Bitmap?> = _orbBackdropFlow.asStateFlow()

    /** 设置折射源；旧图在这里统一回收。与后台 OCR 裁剪互斥，防止读到 recycled Bitmap。 */
    @Synchronized
    fun setOrbBackdrop(bitmap: android.graphics.Bitmap?) {
        val old = _orbBackdropFlow.value
        if (old === bitmap) return
        _orbBackdropFlow.value = bitmap
        if (old != null && !old.isRecycled) {
            runCatching { old.recycle() }
        }
    }

    fun clearOrbBackdrop() = setOrbBackdrop(null)

    /** Independent small crop, not ownership of the renderer's full-screen image. */
    @Synchronized
    fun copyOrbBackdropRegion(region: android.graphics.Rect, stillCurrent: () -> Boolean): android.graphics.Bitmap? {
        if (!stillCurrent()) return null
        val source = _orbBackdropFlow.value ?: return null
        if (source.isRecycled || region.isEmpty || !android.graphics.Rect(0, 0, source.width, source.height).contains(region)) return null
        val copy = runCatching {
            val cropped = android.graphics.Bitmap.createBitmap(source, region.left, region.top, region.width(), region.height())
            if (cropped === source) source.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else cropped
        }.getOrNull() ?: return null
        if (!stillCurrent()) {
            copy.recycle()
            return null
        }
        return copy
    }

    /**
     * 长按后不松手拖动：只移动圆圈，不重新取词。
     *
     * ## 为什么要单独一个入口
     * [presentPending] 会重置状态、触发雾化计时等一整套逻辑，
     * 拖动时每帧调一次会把状态机打乱（计时器反复重置、
     * 已经展开的面板被状态覆盖）。
     *
     * 这里只做一件事：**把圆圈挪到新位置**。
     * 松手时才真正按最终坐标取词（见 BoomRunService.onLongPressUp）。
     *
     * 画面上的圆圈本来就只是一个"我现在按在哪"的指示，
     * 跟随手指移动是符合直觉的（和系统内的拖放、悬浮球一致）。
     */
    fun movePending(x: Float, y: Float) {
        if (_pendingFlow.value == null) return
        _pendingFlow.value = x to y
    }

    fun presentPending(x: Float, y: Float) {
        beginOrbHold()
        _closingFlow.value = false
        _pendingFlow.value = x to y
        _payloadFlow.value = null
        _expandedFlow.value = false
        _visibleFlow.value = true
    }

    val visible: Boolean get() = _visibleFlow.value
    val closing: Boolean get() = _closingFlow.value

    fun present(result: CaptureResult) {
        _closingFlow.value = false
        _pendingFlow.value = null
        /*
         * 新结果必须清空上一次的选中集合。
         *
         * 旧实现不清。选中是按**词块下标**存的，新文本词块数可能更少，
         * 于是残留的下标越界；即使不越界，也会让新面板一打开就
         * 莫名其妙有词块是高亮的 —— 用户"刚炸开就有东西被选中了"。
         */
        _chipSelection.value = emptySet()
        _payloadFlow.value = OverlayPayload.Result(result)
        _expandedFlow.value = false
        _visibleFlow.value = true
    }

    fun expand() {
        if (_visibleFlow.value) {
            stopOrbAnimation()
            _expandedFlow.value = true
        }
    }

    /**
     * 上下翻页。
     *
     * 翻页依赖无障碍会话提供的"整页段落窗口"，无障碍移除后没有这个来源，
     * 因此这里恒返回 false —— 面板上的翻页按钮会因 hasPrevious/hasNext 为 false 自动隐藏。
     * 保留函数签名是为了不牵动调用方。
     */
    fun pageText(direction: String): Boolean = false

    fun beginClosing() {
        if (!_visibleFlow.value) return
        _closingFlow.value = true
    }

    fun presentFailure(message: String) {
        stopOrbAnimation()
        _closingFlow.value = false
        _pendingFlow.value = null
        _chipSelection.value = emptySet()
        _payloadFlow.value = OverlayPayload.Failure(message)
        _expandedFlow.value = true
        _visibleFlow.value = true
    }

    fun hide() {
        _orbPresentationReadyFlow.value = false
        stopOrbAnimation()
        _visibleFlow.value = false
        /* 退场时若正在播放大纲状态动画，也要复位，避免下次打开怪异。 */
        _closingFlow.value = false
        _expandedFlow.value = false
        _closingFlow.value = false
        _payloadFlow.value = null
        _pendingFlow.value = null
        _searchFlow.value = null
        _searchClosingFlow.value = false
        selection.value = null
        _chipSelection.value = emptySet()
    }
}

/** 极轻量日志：本文件在 ui 层，只借 BoomLog 写内存+文件，不引入新依赖。 */
private object BoomLogLike {
    fun w(message: String) {
        runCatching { com.hyperboom.core.BoomLog.w("OverlayState", message) }
    }
}

/** 内嵌搜索页。URL 由 [com.hyperboom.service.SearchEngines] 生成。 */
data class SearchState(
    val query: String,
    val kind: Int,
    val url: String,
)

sealed interface OverlayPayload {
    data class Result(
        val result: CaptureResult,
    ) : OverlayPayload
    data class Failure(val message: String) : OverlayPayload
}

/** 浮层提示条：文案 + 触发时刻（用时刻而不是布尔，连续触发才会重播）。 */
data class OverlayToast(val message: String, val at: Long)
