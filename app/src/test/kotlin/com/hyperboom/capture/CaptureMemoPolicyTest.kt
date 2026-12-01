package com.hyperboom.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 取词结果缓存的可信条件。
 *
 * 这组用例的重点不是"能命中"，而是**什么时候必须不命中** ——
 * 缓存唯一真实风险是把旧内容当成新内容显示，所以每条拒收条件都单独测。
 */
class CaptureMemoPolicyTest {

    private fun entry(
        at: Long = 1_000L,
        x: Float = 500f,
        y: Float = 800f,
        packageName: String = "com.demo",
        w: Int = 1080,
        h: Int = 2400,
        generation: Long = 7L,
        text: String = "屏幕上的文字",
        anchor: Int = 3,
    ) = CaptureMemoPolicy.Entry(at, x, y, packageName, w, h, generation, text, anchor)

    private fun ok(
        e: CaptureMemoPolicy.Entry?,
        now: Long = 1_500L,
        x: Float = 500f,
        y: Float = 800f,
        pkg: String = "com.demo",
        w: Int = 1080,
        h: Int = 2400,
        gen: Long = 7L,
    ) = CaptureMemoPolicy.usable(e, now, x, y, pkg, w, h, gen)

    @Test
    fun sameEverythingHits() {
        assertTrue(ok(entry()))
    }

    @Test
    fun freshEntryWithinSlopHits() {
        assertTrue(ok(entry(), x = 500f + CaptureMemoPolicy.SLOP_PX - 1f))
        assertTrue(ok(entry(), y = 800f - CaptureMemoPolicy.SLOP_PX + 1f))
    }

    @Test
    fun differentAppNeverHits() {
        assertFalse(ok(entry(packageName = "com.other")))
    }

    @Test
    fun emptyPackageNeverHits() {
        assertFalse(ok(entry(packageName = ""), pkg = ""))
    }

    @Test
    fun expiredEntryNeverHits() {
        assertFalse(ok(entry(at = 0L), now = CaptureMemoPolicy.TTL_MS + 1L))
    }

    @Test
    fun clockGoingBackwardsNeverHits() {
        assertFalse(ok(entry(at = 5_000L), now = 1_000L))
    }

    @Test
    fun movedBeyondSlopNeverHits() {
        assertFalse(ok(entry(), x = 500f + CaptureMemoPolicy.SLOP_PX + 1f))
        assertFalse(ok(entry(), y = 800f + CaptureMemoPolicy.SLOP_PX + 1f))
    }

    @Test
    fun screenSizeChangeNeverHits() {
        assertFalse(ok(entry(), w = 2400, h = 1080))
    }

    @Test
    fun safeWindowGenerationChangeNeverHits() {
        assertFalse(ok(entry(), gen = 8L))
    }

    @Test
    fun blankTextNeverHits() {
        assertFalse(ok(entry(text = "   ")))
    }

    @Test
    fun nullEntryNeverHits() {
        assertFalse(ok(null))
    }
}
