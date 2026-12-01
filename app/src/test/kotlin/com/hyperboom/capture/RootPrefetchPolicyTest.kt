package com.hyperboom.capture

import org.junit.Assert.*
import org.junit.Test

class RootPrefetchPolicyTest {
    private fun permits(storedPkg: String? = "app.a", currentPkg: String? = "app.a", storedGen: Long = 2, currentGen: Long = 2,
        at: Long = 1000, now: Long = 1500, storedX: Float = 300f, storedY: Float = 900f, x: Float = 300f, y: Float = 900f) =
        RootPrefetchPolicy.permits(storedPkg, currentPkg, storedGen, currentGen, at, now, storedX, storedY, x, y)

    @Test fun currentGestureSameAppCanReuseResult() { assertTrue(permits()) }
    @Test fun differentAppCannotReuseCachedResult() { assertFalse(permits(currentPkg = "app.b")) }
    @Test fun missingSourceCannotReuseCachedResult() { assertFalse(permits(currentPkg = null)); assertFalse(permits(storedPkg = "")) }
    @Test fun newGestureCannotReuseOldImageOrText() { assertFalse(permits(currentGen = 3)) }
    @Test fun expiredEntryIsRejected() { assertFalse(permits(now = 5001)) }
    @Test fun clockBeforeStoredEntryIsRejected() { assertFalse(permits(now = 999)) }
    @Test fun movementOutsideToleranceIsRejected() { assertFalse(permits(x = 361f)) }
    @Test fun toleranceBoundaryRemainsInclusive() { assertTrue(permits(x = 360f, y = 960f)) }
    @Test fun invalidPointNeverPassesCache() { assertFalse(permits(x = Float.NaN)); assertFalse(permits(storedY = Float.POSITIVE_INFINITY)) }
}
