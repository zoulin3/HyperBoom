package com.hyperboom.capture

/** The menu exemption is permitted ONLY for owned clean pixels, never a fresh screenshot. */
internal object OcrPixelSourcePolicy {
    fun permits(requireCleanPixels: Boolean,hasCleanPixels: Boolean): Boolean = !requireCleanPixels || hasCleanPixels
}
