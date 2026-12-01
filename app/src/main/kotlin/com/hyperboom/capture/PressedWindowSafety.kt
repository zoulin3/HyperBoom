package com.hyperboom.capture

/** Metadata only from a COMPLETED traversal in this exact gesture. Never cached text or pixels. */
internal data class PressedWindowSafety(
    val origin: PressContentWindow, val windowId: Int, val checkedAt: Long,
    val passwords: List<CaptureBounds>, val holdControls: List<CaptureBounds>, val foreignBounds: List<CaptureBounds>,
) {
    companion object { const val MAX_AGE_MS = 8_000L }

    /** A lost accessibility root is not a lost WMS window; other failure reasons stay failures. */
    fun reusable(rootReason: String?, current: PressContentWindow?, windowStillValid: Boolean, now: Long): Boolean =
        rootReason in setOf("no_window", "traversal_incomplete") && windowStillValid && current != null && windowId >= 0 &&
            current.packageName.isNotBlank() && current.packageName != "com.hyperboom" && current == origin &&
            now-checkedAt in 0L..MAX_AGE_MS

    fun denial(x: Float,y: Float,density: Float): String? {
        if (!origin.bounds.contains(x,y)) return "outside_window"
        val margin = kotlin.math.round(density.takeIf { it.isFinite() && it > 0f } ?: 1f).toInt().coerceAtLeast(1)
        if (passwords.any { it.expanded(margin).contains(x,y) }) return "excluded_password"
        if (holdControls.any { it.contains(x,y) }) return "excluded_hold_control"
        if (foreignBounds.any { it.contains(x,y) }) return "outside_window"
        return null
    }
}
