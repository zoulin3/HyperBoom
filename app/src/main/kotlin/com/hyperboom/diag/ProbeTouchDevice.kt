package com.hyperboom.diag

/**
 * 一次性验证：确认 /dev/input 兜底探测能找到触摸屏并读出量程。
 *
 * 只调用 TouchDaemon 里的同一套 ioctl 逻辑（通过反射拿私有方法），
 * 不改任何状态，跑完即弃。用完删除本文件。
 */
object ProbeTouchDevice {

    @JvmStatic
    fun main(args: Array<String>) {
        System.err.println("=== ProbeTouchDevice (uid=" + android.os.Process.myUid() + ") ===")

        /*
         * 用反射调用 TouchDaemon 的私有 probeTouchDeviceFallback()，
         * 这样验证的是**生产代码本身**，不是复制一份逻辑来测。
         */
        val cls = Class.forName("com.hyperboom.capture.root.TouchDaemon")
        val objField = cls.getDeclaredField("INSTANCE").apply { isAccessible = true }
        val instance = objField.get(null)
        val m = cls.getDeclaredMethod("probeTouchDeviceFallback").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val result = m.invoke(instance) as? Triple<String, Int, Int>
        if (result == null) {
            System.err.println("RESULT: null (未找到触摸设备)")
        } else {
            System.err.println("RESULT: path=" + result.first +
                " xMax=" + result.second + " yMax=" + result.third)
        }

        System.err.println("=== done ===")
        Runtime.getRuntime().halt(0)
    }
}
