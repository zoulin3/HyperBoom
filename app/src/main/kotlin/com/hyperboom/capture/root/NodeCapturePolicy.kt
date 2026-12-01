package com.hyperboom.capture.root

import com.hyperboom.capture.CaptureBounds

/** A picture label is metadata, never proof of visible text. No app/word blacklist. */
internal object NodeCapturePolicy {
    data class Action(val id: Int, val label: String = "")

    data class Node(
        val id: Int,
        val bounds: CaptureBounds,
        val text: String = "",
        val description: String = "",
        val className: String = "",
        val depth: Int = 0,
        val childCount: Int = 0,
        val clickable: Boolean = false,
        val editable: Boolean = false,
        /** Actual collection-item/adapter-parent semantics, never guessed from geometry. */
        val listRow: Boolean = false,
        /** Stable within this scan; all descendants inherit their real row identity. */
        val rowId: Int? = null,
        /** Voice-control preflight facts; never used to broaden text/image selection. */
        val longClickable: Boolean = false,
        val parentId: Int? = null,
        val packageName: String = "",
        val visible: Boolean = true,
        val enabled: Boolean = true,
        val actions: List<Action> = emptyList(),
        val viewId: String = "",
        /** Provider/窗口出处的轻量标记；OCR 候选回填按它挑分支，不参与文字判定。 */
        val branch: String = "",
    ) {
        val value: String get() = text.trim().ifEmpty { description.trim() }
        val origin: String get() = if (text.isNotBlank()) "text" else "content_description"
    }

    enum class Route { TEXT, IMAGE_OCR, REGION_OCR }
    data class Decision(val route: Route, val node: Node?, val reason: String)

    private fun textWidget(node: Node): Boolean = node.editable ||
        node.className.contains("TextView", true) || node.className.contains("EditText", true)

    private fun controlWidget(node: Node): Boolean = listOf("Button", "CheckBox", "Switch", "RadioButton", "Spinner")
        .any { node.className.contains(it, true) }

    private fun visualWidget(node: Node): Boolean = listOf(
        "ImageView", "PhotoView", "DraweeView", "TextureView", "SurfaceView", "ZoomView", "PictureView",
    ).any { node.className.contains(it, true) }

    private fun rowLabel(node: Node, density: Float): Boolean = node.listRow &&
        (node.childCount > 0 || (node.bounds.width >= node.bounds.height * 2.5f && node.bounds.height <= 120f * density))

    fun isVisual(node: Node): Boolean = visualWidget(node)

    fun isImage(node: Node, density: Float): Boolean {
        val d = density.takeIf { it.isFinite() && it > 0f } ?: 1f
        val b = node.bounds
        if (b.isEmpty || textWidget(node) || controlWidget(node)) return false
        // Do not turn tiny icons/avatars into full picture OCR, but keep real thumbnails.
        val sizeable = b.width >= 48f * d && b.height >= 48f * d && b.area >= (64f * d) * (64f * d)
        if (!sizeable) return false
        if (visualWidget(node)) return true
        // A contact/result row may expose its name as a description on a wide View.
        // It is not a photograph merely because its rectangle is large.
        if (rowLabel(node, d)) return false
        // Some custom/virtual picture nodes are just View + a filename/description.
        return node.text.isBlank() && node.description.isNotBlank() && node.childCount == 0 &&
            b.width >= 72f * d && b.height >= 72f * d && b.area >= (96f * d) * (96f * d)
    }

    /** A concrete picture widget, not TextureView/SurfaceView/Canvas or a described View. */
    fun isConfirmedPicture(node: Node, density: Float): Boolean = isImage(node, density) &&
        listOf("ImageView", "PhotoView", "DraweeView", "ZoomView", "PictureView")
            .any { node.className.contains(it, true) }

    fun isReadable(node: Node, density: Float): Boolean {
        if (node.bounds.isEmpty || node.value.isBlank() || visualWidget(node) || isImage(node, density)) return false
        if (node.text.isNotBlank()) return node.childCount == 0 || textWidget(node) || node.listRow
        val rowDensity = density.takeIf { it.isFinite() && it > 0f } ?: 1f
        if (rowLabel(node, rowDensity)) return true
        // Keep directly-hit text/control descriptions, not arbitrary container descriptions.
        if (textWidget(node) || controlWidget(node)) return true
        val d = density.takeIf { it.isFinite() && it > 0f } ?: 1f
        return node.clickable && node.childCount == 0 &&
            (node.bounds.width < 72f * d || node.bounds.height < 72f * d)
    }

    /** Do not join different contacts/results just because their text boxes touch. */
    fun sameTextScope(a: Node, b: Node): Boolean =
        if (a.rowId != null || b.rowId != null) a.rowId != null && a.rowId == b.rowId else true

    fun select(nodes: List<Node>, x: Float, y: Float, density: Float): Decision {
        if (!x.isFinite() || !y.isFinite()) return Decision(Route.REGION_OCR, null, "invalid_point")
        val d = density.takeIf { it.isFinite() && it > 0f } ?: 1f
        val image = nodes.asSequence().filter { isImage(it, d) && it.bounds.contains(x, y) }
            .minWithOrNull(compareBy<Node> { it.bounds.area }.thenByDescending { it.depth })
        val visualHit = nodes.asSequence().filter { isVisual(it) && it.bounds.contains(x, y) }
            .minWithOrNull(compareBy<Node> { it.bounds.area }.thenByDescending { it.depth })
        val readable = nodes.filter { isReadable(it, d) }
        val direct = readable.filter { node ->
            val hitOwnVisualChild = node.listRow && visualHit != null && visualHit.rowId == node.rowId &&
                visualHit.depth > node.depth
            !hitOwnVisualChild && node.bounds.contains(x, y) && (image == null ||
                (node.origin == "text" && node.depth > image.depth && image.bounds.contains(node.bounds)))
        }.minWithOrNull(compareBy<Node> { it.bounds.area }.thenBy { if (it.origin == "text") 0 else 1 }.thenByDescending { it.depth })
        if (direct != null) return Decision(Route.TEXT, direct, "direct_${direct.origin}")
        if (image != null) return Decision(Route.IMAGE_OCR, image, "image_node")
        // Tiny avatars/icons are still visual obstacles, even though they are too small
        // to be confirmed photo OCR. Never substitute the contact row's nearby name.
        if (visualHit != null) return Decision(Route.REGION_OCR, null, "visual_node_not_text")

        // Rectangle-edge distance, with a hard local radius. A remote toolbar must not win.
        val nearby = readable.asSequence().filter { it.origin == "text" }.map { node ->
            node to node.bounds.distanceSquared(x, y)
        }.filter { (node, distance) ->
            val radius = maxOf(12f * d, minOf(24f * d, node.bounds.height * 0.35f))
            distance <= radius * radius
        }.minWithOrNull(compareBy<Pair<Node, Float>> { it.second }.thenBy { it.first.bounds.area })?.first
        if (nearby != null) return Decision(Route.TEXT, nearby, "near_text")
        return Decision(Route.REGION_OCR, null, "no_local_text")
    }

    /**
     * OCR 命中之后，用可读节点把**整段**补回来。
     *
     * ## 为什么需要它
     *
     * 节点树里明明有可读文字，[select] 却因为触点离它超过本地半径、
     * 或者被一个小图标挡住而判 `no_local_text`，整段交给 OCR 去认。
     * 结果同一段话既能被节点树读到、又被 OCR 认一遍：慢一倍，识别质量还更差
     * （OCR 会断行、丢标点）。
     *
     * 现在只在 OCR **已经命中**的那块矩形里、按同一段落规则回填：
     * - 只认 `origin == text`、[isReadable]、且包名等于期望包名的节点；
     * - 矩形必须落在 OCR 裁剪框内（框内即"用户按的那一块"，不是整页）；
     * - 按 [sameTextScope] 分段落，取面积最大的那一段（也就是最像正文的一段）。
     *
     * 回填是对 OCR 结果的**追加**，不是替换：调用方拿不到 [fill] 的返回值时
     * 仍然用 OCR 原文，所以这条路径不可能让原本能用的取词变差。
     */
    fun fill(
        nodes: List<Node>, region: CaptureBounds, x: Float, y: Float, density: Float, packageName: String,
    ): NodeCapturePolicy.Node? {
        if (region.isEmpty || nodes.isEmpty()) return null
        val d = density.takeIf { it.isFinite() && it > 0f } ?: 1f
        val candidates = nodes.filter { node ->
            val center = CaptureBounds(
                (node.bounds.left + node.bounds.right) / 2, (node.bounds.top + node.bounds.bottom) / 2,
                (node.bounds.left + node.bounds.right) / 2 + 1, (node.bounds.top + node.bounds.bottom) / 2 + 1,
            )
            node.origin == "text" && (packageName.isEmpty() || node.packageName == packageName) &&
                isReadable(node, d) && region.contains(center.left.toFloat(), center.top.toFloat())
        }
        if (candidates.isEmpty()) return null
        val groups = mutableListOf<MutableList<Node>>()
        for (node in candidates) {
            val group = groups.firstOrNull { existing -> existing.any { sameTextScope(it, node) } }
            if (group != null) group.add(node) else groups.add(mutableListOf(node))
        }
        return groups.maxByOrNull { group -> group.sumOf { it.bounds.area.toDouble() } }
            ?.minWithOrNull(compareBy<Node> { it.bounds.distanceSquared(x, y) })
    }

    /**
     * 把回填段落拼成最终文字，并按触点重新算锚点。
     *
     * 排序与 [RootNodeMain] 的段落合并保持一致（上到下、左到右），
     * 这样同一段话不管走节点树还是走 OCR 回填，下标与顺序都一致。
     */
    fun paragraphText(group: List<Node>, target: Node, x: Float, y: Float, maxChars: Int): Pair<String, Int>? {
        if (group.isEmpty()) return null
        val ordered = group.sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))
        val joined = ordered.joinToString("\n") { it.value }
        val anchor = ordered.takeWhile { it.id != target.id }.sumOf { it.value.length + 1 } +
            offsetIn(ordered.firstOrNull { it.id == target.id } ?: target, x, y)
        return joined.take(maxChars) to anchor.coerceIn(0, (joined.length - 1).coerceAtLeast(0))
    }

    /** 触点落在这一行文字块里的第几个字；与 RootNodeMain 的几何估算同一套规则。 */
    fun offsetIn(node: Node, x: Float, y: Float): Int {
        val length = node.value.length
        if (length == 0) return 0
        val width = node.bounds.width
        if (width <= 0) return length / 2
        val ratio = ((x - node.bounds.left) / width).coerceIn(0f, 1f)
        return (ratio * length).toInt().coerceIn(0, length - 1)
    }
}
