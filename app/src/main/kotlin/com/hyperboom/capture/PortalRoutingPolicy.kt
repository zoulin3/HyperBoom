package com.hyperboom.capture

/** Native portal text for WeChat/QQ. Missing nodes or Canvas pixels are NOT image evidence. */
internal object PortalRoutingPolicy {
    const val WECHAT = "com.tencent.mm"
    const val QQ = "com.tencent.mobileqq"
    const val MAX_AGE_MS = 4_500L
    const val WAIT_MS = 650L
    private const val POINT_SLOP = 120f

    fun supports(packageName: String?): Boolean = packageName == WECHAT || packageName == QQ

    /** User-requested WeChat + QQ downgrade after root/native miss. A known source is
     * required; image type alone is no longer the gate. Root safety and settings still apply. */
    @Suppress("UNUSED_PARAMETER")
    fun permitsOcr(packageName: String?, confirmedImage: Boolean): Boolean = !packageName.isNullOrBlank()

    fun matches(
        source: String?, target: String?, producedAt: Long, gestureStartedAt: Long, now: Long,
        sourceX: Float, sourceY: Float, x: Float, y: Float, bounds: CaptureBounds?,
    ): Boolean {
        if (!supports(source) || source != target || !x.isFinite() || !y.isFinite() || x < 0f || y < 0f) return false
        if (producedAt <= 0L || now - producedAt !in 0L..MAX_AGE_MS) return false
        // Small allowance covers scheduling of the native callback versus our DOWN message.
        if (gestureStartedAt > 0L && producedAt < gestureStartedAt - 100L) return false
        val validPoint = sourceX.isFinite() && sourceY.isFinite() && sourceX >= 0f && sourceY >= 0f
        // Actual content geometry is authoritative: a nearby point outside this paragraph
        // may belong to the picture below. Distance tolerance must not override that boundary.
        if (bounds != null && !bounds.isEmpty) return bounds.contains(x, y) && (!validPoint || bounds.contains(sourceX, sourceY))
        return validPoint && kotlin.math.abs(sourceX - x) <= POINT_SLOP && kotlin.math.abs(sourceY - y) <= POINT_SLOP
    }

    /** Native text is not allowed to bypass a root/keyboard/password/voice-control denial. */
    fun permitsNativeText(
        reason: String?, confirmedImage: Boolean, contentBounds: CaptureBounds?,
        passwords: List<CaptureBounds>, x: Float, y: Float,
    ): Boolean {
        if (confirmedImage || (reason != null && reason != "no_text")) return false
        if (passwords.isNotEmpty() && contentBounds == null) return false
        return passwords.none { it.contains(x, y) || contentBounds?.intersects(it) == true }
    }

    fun intentionalExclusion(reason: String?): Boolean = reason in setOf(
        "excluded_input_method", "excluded_app", "excluded_hold_control", "excluded_password",
    )

    fun imageEvidence(bounds: CaptureBounds?, x: Float, y: Float, otherMode: Boolean, hasBitmap: Boolean, hasImageUrl: Boolean): Boolean =
        !otherMode && (hasBitmap || hasImageUrl) && bounds?.contains(x, y) == true
}
