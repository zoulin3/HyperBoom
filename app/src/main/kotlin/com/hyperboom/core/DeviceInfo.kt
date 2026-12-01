package com.hyperboom.core

import android.content.Context
import android.os.Build

/** 设备与版本快照，供崩溃记录与问题报告复用。 */
object DeviceInfo {

    /** 只取版本名，给首页结论卡的「版本 x.y.z」用。 */
    fun versionName(): String {
        val ctx = appContext ?: return "?"
        return runCatching {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        }.getOrNull() ?: "?"
    }

    fun appVersionLine(): String {
        val ctx = appContext ?: return "HyperBoom unknown"
        val pm = ctx.packageManager
        val info = runCatching { pm.getPackageInfo(ctx.packageName, 0) }.getOrNull()
        val name = info?.versionName ?: "?"
        val code = if (Build.VERSION.SDK_INT >= 28) {
            info?.longVersionCode ?: 0L
        } else {
            @Suppress("DEPRECATION")
            (info?.versionCode ?: 0).toLong()
        }
        return "HyperBoom $name ($code)  pkg=${ctx.packageName}"
    }

    fun summaryLine(): String =
        "${Build.MANUFACTURER} ${Build.MODEL} | Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) " +
            "| abi=${Build.SUPPORTED_ABIS.firstOrNull() ?: "?"} | hyperos=${hyperOsVersion()}"

    private fun hyperOsVersion(): String {
        val v = runCatching {
            val clazz = Class.forName("android.os.SystemProperties")
            val get = clazz.getMethod("get", String::class.java, String::class.java)
            get.invoke(null, "ro.mi.os.version.name", "") as String
        }.getOrNull()
        return v?.takeIf { it.isNotBlank() } ?: "-"
    }

    @Volatile
    var appContext: Context? = null
}
