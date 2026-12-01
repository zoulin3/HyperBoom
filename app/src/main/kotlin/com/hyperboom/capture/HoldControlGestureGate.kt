package com.hyperboom.capture

/** Main-thread voice-gesture ownership. A primary-finger UP is not an all-fingers UP. */
internal class HoldControlGestureGate {
    private var pointerCount = -1
    private var contactEpoch = 0L
    private var generation = -1L
    private var deniedGeneration = -1L
    private var deniedEpoch = -1L
    private var deniedPackage: String? = null

    val isSuppressed: Boolean get() = generation >= 0L && deniedGeneration == generation
    val allPointersReleased: Boolean get() = pointerCount == 0

    fun onPointerCount(count: Int) {
        if (count !in 0..64) return
        if (count > 0 && pointerCount <= 0) contactEpoch++
        pointerCount = count
        // Do not clear denial here: the previous gesture's delayed UP/relay can follow
        // count=0. Only a verified new DOWN starts the next generation.
    }

    fun owns(token: Long): Boolean = generation == token

    fun canBeginHostPress(): Boolean = !isSuppressed || pointerCount <= 0 || contactEpoch != deniedEpoch

    fun begin(token: Long): Boolean {
        if (!canBeginHostPress()) return false
        generation = token
        deniedGeneration = -1L
        deniedEpoch = -1L
        deniedPackage = null
        return true
    }

    fun suppress(token: Long, packageName: String?): Boolean {
        if (token != generation || packageName != "com.tencent.mm") return false
        deniedGeneration = token
        deniedEpoch = contactEpoch
        deniedPackage = packageName
        return true
    }

    fun suppressesSource(packageName: String?): Boolean = isSuppressed && packageName == deniedPackage

    fun resetLifecycle() {
        pointerCount = -1
        generation = -1L
        deniedGeneration = -1L
        deniedEpoch = -1L
        deniedPackage = null
    }
}
