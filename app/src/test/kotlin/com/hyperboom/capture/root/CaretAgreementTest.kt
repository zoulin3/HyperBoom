package com.hyperboom.capture.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 光标采信规则的回归测试。
 *
 * 核心场景：**系统选择器高亮某段文字时，指纹不能被拽到高亮区**。
 */
class CaretAgreementTest {

    @Test fun highlightedRangeIsNeverTrusted() {
        // 高亮 10..20，但几何估算认为触点在 3 附近 → 必须拒绝，
        // 否则标记会被拽到高亮起点 10（用户报的就是这个）。
        assertNull(CaretAgreement.accept(10, 20, 100, 3))
        // 即使估算恰好接近高亮起点，也不采信：高亮与触点无关。
        assertNull(CaretAgreement.accept(10, 20, 100, 10))
    }

    @Test fun collapsedCaretAgreeingWithEstimateIsTrusted() {
        assertEquals(5, CaretAgreement.accept(5, 5, 100, 5))
        // 相差一个字以内仍然可信（估算本身有 ±1 误差）。
        assertEquals(5, CaretAgreement.accept(5, 5, 100, 4))
        assertEquals(5, CaretAgreement.accept(5, 5, 100, 6))
    }

    @Test fun staleCaretFarFromEstimateIsRejected() {
        assertNull(CaretAgreement.accept(2, 2, 100, 40))
        assertNull(CaretAgreement.accept(40, 40, 100, 2))
    }

    @Test fun outOfRangeValuesAreRejected() {
        assertNull(CaretAgreement.accept(-1, -1, 100, 0))
        assertNull(CaretAgreement.accept(100, 100, 100, 99))
        assertNull(CaretAgreement.accept(5, 200, 100, 5))
        assertNull(CaretAgreement.accept(0, 0, 0, 0))
    }
}