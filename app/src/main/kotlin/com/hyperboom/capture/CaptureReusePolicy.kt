package com.hyperboom.capture

import com.hyperboom.capture.root.RootNodeClient

/**
 * 按下阶段已经**完整**取到文字时，长按成立就不必再跑一遍 root 节点树。
 *
 * ## 为什么需要它
 *
 * 美团这类页面有两个特点：
 * - 节点很多（实测一次遍历 911~1205 个节点，触到 4000/1000ms 预算后走第二遍）；
 * - 页面自绘程度高，长按会弹自己的菜单，导致取词变慢。
 *
 * 于是「按下预取 + 长按后再取一次」等于把最贵的遍历做两遍：
 * 真机日志里一次长按 root=2329ms、总耗时 2563ms，其中大量时间是重复劳动。
 *
 * ## 采信条件（全部满足才复用）
 *
 * 1. 预取**成功**拿到了文字，且来源就是 root 节点树；
 * 2. 没有拖动（拖动后触点已经不在原处，预取结果不能代表松手位置）；
 * 3. 同一次手指、同一个应用、同一个手势代次，预取在 [MAX_AGE_MS] 内；
 * 4. 预取本身**不是**靠"遍历不完整 + 同手势安全审计"勉强放行的
 *    （那种结果本来就不完整，再采信一次只会把误差放大）。
 *
 * 任何一条不满足就返回 false，调用方照旧重新取词 —— 所以这条捷径不可能
 * 让原本能取到的场景取不到，最坏情况只是没省下时间。
 */
internal object CaptureReusePolicy {
    /** 预取结果的可用时限；长按最短 300ms，留足余量。 */
    const val MAX_AGE_MS = 6_000L

    fun reusable(
        outcome: RootNodeClient.Outcome?,
        moved: Boolean,
        samePackage: Boolean,
        ageMs: Long,
    ): Boolean {
        if (outcome == null) return false
        val result = outcome.result ?: return false
        if (result.kind != CaptureResult.Kind.TEXT) return false
        if (result.source != CaptureResult.Source.ROOT_NODES) return false
        if (result.text.isBlank()) return false
        if (moved) return false
        if (!samePackage) return false
        if (outcome.usedPinnedSafety) return false
        return ageMs >= 0L && ageMs <= MAX_AGE_MS
    }
}
