package com.hyperboom.touch

/** Event-driven contact count, separate from the existing primary-finger gesture detector. */
internal class PointerContactState {
    private var slots = 0L
    val count: Int get() = java.lang.Long.bitCount(slots)

    /** Returns a new count only on a real contact transition; MOVE produces no signal. */
    fun update(slot: Int, trackingId: Int): Int? {
        if (slot !in 0..63) return null
        val bit = 1L shl slot
        val before = slots
        slots = if (trackingId >= 0) slots or bit else slots and bit.inv()
        return if (before == slots) null else count
    }

    fun clear(): Int? {
        if (slots == 0L) return null
        slots = 0L
        return 0
    }
}
