package com.hyperboom.capture

/** Same gesture, same app, monotonic age and nearby coordinates; never reuse an image label. */
internal object RootPrefetchPolicy {
    fun permits(
        storedPackage: String?, currentPackage: String?, storedGeneration: Long, currentGeneration: Long,
        at: Long, now: Long, storedX: Float, storedY: Float, x: Float, y: Float,
    ): Boolean = !currentPackage.isNullOrBlank() && storedPackage == currentPackage &&
        storedGeneration == currentGeneration && now - at in 0L..4_000L &&
        storedX.isFinite() && storedY.isFinite() && x.isFinite() && y.isFinite() &&
        kotlin.math.abs(storedX - x) <= 60f && kotlin.math.abs(storedY - y) <= 60f
}
