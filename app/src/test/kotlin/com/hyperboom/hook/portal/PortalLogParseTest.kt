package com.hyperboom.hook.portal

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * `PortalLog.parseLogLevel` 的解析契约。
 *
 * ## 为什么这条路径值得单测
 *
 * 模块侧（传送门进程、宿主 App 进程）拿不到主应用的 SharedPreferences 对象，
 * 只能**跨 UID 直接读 XML 文件**来知道用户有没有开日志：
 *
 * ```
 * /data/data/com.hyperboom/shared_prefs/hyperboom.xml
 * ```
 *
 * SharedPreferences 的序列化格式由系统决定。一旦格式变化，正则匹配不上，
 * 函数就静默返回 0 —— 表现是"用户在设置里打开了日志，但 LSPosed 里一行没有"，
 * 而且**没有任何报错**，排查成本极高。
 *
 * 所以这里把真实会出现的几种序列化形态都钉死。
 */
class PortalLogParseTest {

    @Test
    fun readsIntPrefSerializedByAndroid() {
        // Android 写 int 时的标准序列化形式。
        val xml = """<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <int name="log_level" value="2" />
    <boolean name="orb_enabled" value="true" />
</map>"""
        assertEquals(2, PortalLog.parseLogLevel(xml))
    }

    @Test
    fun zeroMeansDisabled() {
        val xml = """<map><int name="log_level" value="0" /></map>"""
        assertEquals(0, PortalLog.parseLogLevel(xml))
    }

    @Test
    fun missingKeyFallsBackToDisabled() {
        // 用户从没进过设置页 / prefs 被清空。
        val xml = """<map><boolean name="orb_enabled" value="true" /></map>"""
        assertEquals(0, PortalLog.parseLogLevel(xml))
    }

    @Test
    fun emptyOrMalformedFileFallsBackToDisabled() {
        // 文件被写坏、截断、或不是 prefs 格式：既不能崩，也不能误判成开启。
        assertEquals(0, PortalLog.parseLogLevel(""))
        assertEquals(0, PortalLog.parseLogLevel("<map>"))
        assertEquals(0, PortalLog.parseLogLevel("not xml at all"))
    }

    @Test
    fun toleratesDifferentAttributeOrdering() {
        /*
         * 属性顺序在 XML 语义上无关，但在不同系统版本 / 手写文件里
         * 确实出现过 value 在 name 之前的形态。正则必须吃得下。
         */
        val xml = """<map><int value="3" name="log_level" /></map>"""
        assertEquals(3, PortalLog.parseLogLevel(xml))
    }

    @Test
    fun doesNotConfuseOtherKeysContainingLogLevel() {
        /*
         * 关键防误判：文件里可能同时有 log_level_verbose / portal_log_level
         * 这类前缀/后缀相似的键。正则要求 name 精确等于 log_level，
         * 不能因为包含子串就把别的开关当成本开关。
         */
        val xml = """<map>
            <int name="portal_log_level" value="9" />
            <int name="log_level_verbose" value="8" />
        </map>"""
        assertEquals(0, PortalLog.parseLogLevel(xml))
    }

    @Test
    fun readsTheExactLogLevelAmongSiblingPrefs() {
        // 真实 prefs 文件里 log_level 通常不是唯一的键。
        val xml = """<map>
            <int name="long_press_ms" value="380" />
            <int name="log_level" value="1" />
            <int name="slop_px" value="24" />
        </map>"""
        assertEquals(1, PortalLog.parseLogLevel(xml))
    }
}
