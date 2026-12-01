package com.hyperboom.diag

/**
 * 一次性诊断：检查 android.system.Os.ioctlInt 是否可用，以及 EVIOCGBIT 请求码是否正确。
 * 跑完即弃，用完删除。
 */
object ProbeIoctl {

    @JvmStatic
    fun main(args: Array<String>) {
        System.err.println("=== ProbeIoctl ===")

        /* 1) 列出 android.system.Os 里所有含 ioctl 的方法 */
        runCatching {
            val os = Class.forName("android.system.Os")
            os.declaredMethods.filter { it.name.contains("ioctl", ignoreCase = true) }
                .forEach { m ->
                    System.err.println(
                        "  method: " + m.name + "(" +
                            m.parameterTypes.joinToString(",") { it.name } + ")",
                    )
                }
        }.onFailure { System.err.println("  reflect failed: " + it) }

        /* 2) 尝试直接读 event5 的 ABS 能力位 */
        runCatching {
            val fd = android.system.Os.open(
                "/dev/input/event5",
                android.system.OsConstants.O_RDONLY,
                0,
            )
            System.err.println("  opened fd ok")

            val os = Class.forName("android.system.Os")
            val candidates = os.declaredMethods.filter { it.name.contains("ioctl", true) }
            for (m in candidates) {
                System.err.println("  try " + m.name + " params=" + m.parameterTypes.size)
            }

            android.system.Os.close(fd)
        }.onFailure { System.err.println("  open failed: " + it) }

        System.err.println("=== done ===")
        Runtime.getRuntime().halt(0)
    }
}
