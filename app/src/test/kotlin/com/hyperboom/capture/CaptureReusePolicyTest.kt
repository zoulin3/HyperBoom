package com.hyperboom.capture

import com.hyperboom.capture.root.RootNodeClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 按下预取能否被长按直接复用。
 *
 * 这些用例的意义是"捷径只在安全的时候启用"：
 * 有任何一条不满足就必须重新取词，宁可慢也不要用错的结果。
 */
class CaptureReusePolicyTest {

    private fun outcome(
        text: String = "正文",
        source: CaptureResult.Source = CaptureResult.Source.ROOT_NODES,
        usedPinnedSafety: Boolean = false,
    ): RootNodeClient.Outcome {
        val result = if (text.isEmpty()) null else CaptureResult(
            text = text,
            anchorOffset = 0,
            source = source,
            packageName = "com.sankuai.meituan",
            x = 10f,
            y = 20f,
            elapsedMs = 100,
        )
        return RootNodeClient.Outcome(result, if (text.isEmpty()) "no_text" else null, emptyList(),
            usedPinnedSafety = usedPinnedSafety)
    }

    @Test fun freshRootTextIsReusable() {
        assertTrue(CaptureReusePolicy.reusable(outcome(), moved = false, samePackage = true, ageMs = 300))
    }

    @Test fun draggingDisablesReuse() {
        assertFalse(CaptureReusePolicy.reusable(outcome(), moved = true, samePackage = true, ageMs = 300))
    }

    @Test fun differentPackageDisablesReuse() {
        assertFalse(CaptureReusePolicy.reusable(outcome(), moved = false, samePackage = false, ageMs = 300))
    }

    @Test fun staleOrNegativeAgeIsRejected() {
        assertFalse(CaptureReusePolicy.reusable(outcome(), false, true, CaptureReusePolicy.MAX_AGE_MS + 1))
        assertFalse(CaptureReusePolicy.reusable(outcome(), false, true, -1))
    }

    @Test fun missingResultIsRejected() {
        assertFalse(CaptureReusePolicy.reusable(outcome(text = ""), false, true, 100))
        assertFalse(CaptureReusePolicy.reusable(null, false, true, 100))
    }

    @Test fun ocrSourceIsNotTreatedAsPrefetchHit() {
        assertFalse(CaptureReusePolicy.reusable(outcome(source = CaptureResult.Source.OCR), false, true, 100))
    }

    @Test fun pinnedSafetyReuseIsNotTrustedAgain() {
        assertFalse(CaptureReusePolicy.reusable(outcome(usedPinnedSafety = true), false, true, 100))
    }
}
