package com.hyperboom.capture

/** The source is full-screen. Large movement alone cannot invalidate an otherwise owned image. */
internal object OcrBackdropReusePolicy {
    fun permits(storedGeneration: Long,currentGeneration: Long,storedPackage: String?,packageName: String?,
        at: Long,now: Long,storedX: Float,storedY: Float,x: Float,y: Float,
        validatedWindow: CaptureBounds?): Boolean {
        if (storedGeneration != currentGeneration || packageName.isNullOrBlank() || storedPackage != packageName ||
            !x.isFinite() || !y.isFinite()) return false
        val maximum = if (validatedWindow == null) 4_000L else PressedWindowSafety.MAX_AGE_MS
        if (now-at !in 0L..maximum) return false
        if (validatedWindow != null) return validatedWindow.contains(x,y)
        return storedX.isFinite() && storedY.isFinite() &&
            kotlin.math.abs(storedX-x)<=400f && kotlin.math.abs(storedY-y)<=400f
    }
}
