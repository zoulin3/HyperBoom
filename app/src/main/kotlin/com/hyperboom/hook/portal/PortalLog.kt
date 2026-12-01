package com.hyperboom.hook.portal

import android.util.Log
import io.github.libxposed.api.XposedModule

/**
 * 传送门链路的日志出口。
 *
 * 只走模块的 [XposedModule.log]，不写文件、不上报：
 * 传送门拿到的就是用户屏幕上的真实文字，落盘等于把用户内容存进自己目录，
 * 没必要也不该做。
 */
object PortalLog {

    private const val TAG = "HyperBoom/Portal"

    @Volatile
    private var module: XposedModule? = null

    /**
     * 默认关闭。传送门几乎每次选中都会回调，
     * debug 全开会把 LSPosed 日志刷满，反而盖住关键行。
     */
    @Volatile
    var verbose: Boolean = false

    fun attach(module: XposedModule) {
        this.module = module
    }


    /**
     * 日志开关是否打开。
     *
     * 模块进程拿不到主应用的 SharedPreferences 对象（UID 不同），
     * 直接读文件：`/data/data/<包名>/shared_prefs/hyperboom.xml`
     * 里的 `log_level` > 0 即为开启。读不到按关闭处理 ——
     * 宁可少记，也不要在用户关掉后还刷屏。
     */
    private fun enabled(): Boolean = runCatching {
        val f = java.io.File(PREFS_PATH)
        if (!f.exists()) return false
        parseLogLevel(f.readText()) > 0
    }.getOrDefault(false)

    /**
     * 从 SharedPreferences XML 文本里取 `log_level`。
     *
     * ## 为什么单独抽出来
     *
     * 这是跨 UID 直接读别进程文件的脆弱路径：格式一变（比如 Android
     * 换了序列化方式）就会静默返回 0、日志永久关闭，而且**没有任何报错**。
     * 抽成纯函数才能对它写单元测试。
     *
     * 缺失、格式不匹配、值非数字都返回 0（= 关闭），符合"宁可不记"的原则。
     */
    internal fun parseLogLevel(xml: String): Int {
        /*
         * XML 属性顺序在语义上无关，但 Android 不同版本 / 手写文件里
         * 确实出现过 value 在 name 之前的形态。原正则假定
         * `name="log_level" value="N"` 固定相邻且同序，遇到
         * `<int value="3" name="log_level" />` 会解析失败并静默返回 0
         * （表现是"用户开了日志但一行都没有"）。
         *
         * 这里改成两步：先锁定所有声明 log_level 的元素片段，
         * 再从片段里单独取 value。同时要求 name 精确等于 log_level，
         * 避免把 portal_log_level / log_level_verbose 这类相似键误判。
         */
        val element = LOG_LEVEL_ELEMENT.find(xml) ?: return 0
        val value = VALUE_ATTR.find(element.value) ?: return 0
        return value.groupValues[1].toIntOrNull() ?: 0
    }

    private const val PREFS_PATH = "/data/data/com.hyperboom/shared_prefs/hyperboom.xml"

    /** 锁定 name 精确为 log_level 的 prefs 条目（int/bool/string 均可）。 */
    private val LOG_LEVEL_ELEMENT = Regex("<(?:int|long|float|string)?\\s*[^>]*?name=\"log_level\"[^>]*/?>")

    /** 从条目片段里取 value 属性。 */
    private val VALUE_ATTR = Regex("value=\"(-?\\d+)\"")

    fun i(message: String) {
        /*
         * 日志开关关着时**完全不输出**。
         *
         * 模块侧运行在别人的进程里（传送门、宿主 App），同样是本应用的
         * 一部分输出，用户关掉日志后不该还能在 logcat 里刷到。
         * 这里直接读主进程的那份开关（跨 UID 读不到时按 false 处理）。
         */
        if (!enabled()) return
        runCatching { module?.log(Log.INFO, TAG, message) }
    }

    fun d(message: String) {
        if (!verbose) return
        runCatching { module?.log(Log.DEBUG, TAG, message) }
    }

    fun w(message: String, error: Throwable? = null) {
        if (!enabled()) return
        val detail = error?.let { "${it.javaClass.simpleName}: ${it.message}" }.orEmpty()
        runCatching {
            module?.log(Log.WARN, TAG, if (detail.isEmpty()) message else "$message ($detail)")
        }
    }

    fun e(message: String, error: Throwable? = null) {
        if (!enabled()) return
        val detail = error?.let { "${it.javaClass.simpleName}: ${it.message}" }.orEmpty()
        runCatching {
            module?.log(Log.ERROR, TAG, if (detail.isEmpty()) message else "$message ($detail)")
        }
    }
}
