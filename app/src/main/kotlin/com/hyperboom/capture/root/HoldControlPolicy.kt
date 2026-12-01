package com.hyperboom.capture.root

import com.hyperboom.capture.CaptureBounds
import java.util.Locale

/** Voice-control semantics only. Never a word blacklist, package-wide ban or coordinate rule. */
internal object HoldControlPolicy {
    const val WECHAT = "com.tencent.mm"
    const val REASON = "excluded_hold_control"
    private const val MAX_PARENT_DEPTH = 64

    // Voice labels verified in WeChat 8.0.78 resources, plus the existing talk/record aliases.
    // Switch-to-voice, tutorials and video-recording labels are deliberately NOT in this set.
    private val labels = setOf(
        "按住说话", "按住说话，开始录音", "按住录音", "按住录制",
        "松开发送", "松开结束", "松开完成", "松开取消", "上滑取消",
        "手指上滑，取消发送", "松开手指，取消发送",
        "手指上滑，取消录音", "松开手指，取消录音",
        "holdtotalk", "holdtorecord", "releasetosend", "slideuptocancel",
    ).map(::normalizeLabel).toSet()

    data class Match(val labelId: Int, val controlId: Int, val bounds: CaptureBounds, val evidence: String)

    fun supports(packageName: String?): Boolean = packageName == WECHAT

    fun normalizeLabel(value: String): String = buildString(value.length) {
        for (ch in value) if (!Character.isWhitespace(ch) && !Character.isSpaceChar(ch)) append(ch)
    }.lowercase(Locale.ROOT)

    fun isVoiceLabel(value: String): Boolean = normalizeLabel(value) in labels

    fun isButtonRole(node: NodeCapturePolicy.Node): Boolean =
        node.className.substringAfterLast('.').endsWith("Button", ignoreCase = true)

    private fun voiceAction(node: NodeCapturePolicy.Node): Boolean = node.actions.any { isVoiceLabel(it.label) }
    private fun actionable(node: NodeCapturePolicy.Node): Boolean = node.enabled &&
        (node.clickable || node.longClickable || node.actions.any { it.id == 16 || it.id == 32 } || voiceAction(node))

    private fun controlEvidence(node: NodeCapturePolicy.Node): String? {
        if (!actionable(node)) return null
        if (isButtonRole(node)) return "button_label"
        if (voiceAction(node)) return "voice_action"
        // A custom accessibility-described control is acceptable. A selectable TextView,
        // edit field or collection/chat row with a copied description is not a recorder.
        val textRole = node.editable || node.className.contains("TextView", true) ||
            node.className.contains("EditText", true)
        if (!textRole && !node.listRow && node.rowId == null && isVoiceLabel(node.description)) return "voice_description"
        return null
    }

    /** Fast probe may inspect a hit button's padded descendants even if its label isn't hit. */
    fun expandsControlSubtree(node: NodeCapturePolicy.Node): Boolean = controlEvidence(node) != null

    fun matches(nodes: List<NodeCapturePolicy.Node>, packageName: String, verifiedVoiceIds: Set<String> = emptySet()): List<Match> {
        if (!supports(packageName)) return emptyList()
        // Duplicate identities are ambiguous; do not follow a guessed parent relationship.
        val duplicates = nodes.groupingBy { it.id }.eachCount().filterValues { it != 1 }.keys
        val byId = nodes.filterNot { it.id in duplicates }.associateBy { it.id }
        val result = mutableListOf<Match>()
        // Verified resource identity is stronger than transient click/enabled flags.
        // The 8.0.78 native touch listener owns this Button and changes/disables it
        // during recording. Never infer this identity from its coordinates or text.
        for (node in nodes) if (node.id !in duplicates && node.packageName == packageName &&
            node.visible && !node.bounds.isEmpty && node.viewId in verifiedVoiceIds) {
            result.add(Match(node.id,node.id,node.bounds,"verified_voice_resource"))
        }
        for (label in nodes) {
            if (label.id in duplicates || !eligible(label, packageName)) continue
            if (!isVoiceLabel(label.text) && !isVoiceLabel(label.description) && !voiceAction(label)) continue
            var current: NodeCapturePolicy.Node? = label
            val seen = HashSet<Int>()
            repeat(MAX_PARENT_DEPTH) {
                val candidate = current ?: return@repeat
                if (!seen.add(candidate.id) || !eligible(candidate, packageName) ||
                    !candidate.bounds.contains(label.bounds)) { current = null; return@repeat }
                if (actionable(candidate)) {
                    val evidence = controlEvidence(candidate)
                    if (evidence != null) result.add(Match(label.id,candidate.id,candidate.bounds,evidence))
                    // The nearest real interactive ancestor wins; never climb past a chat
                    // bubble into an unrelated screen-sized clickable container.
                    current = null
                } else current = candidate.parentId?.let(byId::get)
            }
        }
        return result.distinctBy { it.controlId }
    }

    private fun eligible(node: NodeCapturePolicy.Node, packageName: String): Boolean =
        node.visible && node.enabled && !node.bounds.isEmpty && node.packageName == packageName

    fun hit(nodes: List<NodeCapturePolicy.Node>, packageName: String, x: Float, y: Float, verifiedVoiceIds: Set<String> = emptySet()): Match? =
        if (!x.isFinite() || !y.isFinite()) null else matches(nodes,packageName,verifiedVoiceIds)
            .filter { it.bounds.contains(x,y) }.minByOrNull { it.bounds.area }
}
