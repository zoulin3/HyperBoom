package com.hyperboom.hook.portal

import io.github.libxposed.api.XposedModule

/**
 * 只做一件事：**掐掉传送门自己的浮窗**。
 *
 * ## 为什么还需要它
 *
 * 取词链路已经整体搬到 root 节点树（见 [com.hyperboom.capture.root]），
 * 传送门不再是我们任何一个字的来源。但它在系统层面仍然会工作：
 * 用户长按文字时，传送门照样会自己取词、自己弹一个胶囊。
 *
 * 那个胶囊会和我们的面板抢屏幕 —— 两个 UI 各自收尾不同步，
 * 表现就是"系统胶囊一直挂着不走"。所以仍然要掐掉它。
 *
 * ## 为什么只 hook addToWindow 一个点
 *
 * 掐掉之后原生视图**从来没有被挂上窗口**，它自己的
 * `removeFromWindow` / `onDestroy` 都会走"没显示"分支直接返回，
 * 不需要我们跟着收。少挂两个点，就少两处跨 ROM 失效风险。
 *
 * ## 为什么不再拦传送门自杀
 *
 * 以前面板画在传送门进程里，所以它一死面板就没了，必须拦
 * `stopSelfProcess` / `scheduleStopSelfJob`。
 * 现在面板在**我们自己**的进程里，传送门死不死与我们无关 ——
 * 让它回归正常生命周期反而更干净（不占内存、不额外耗电）。
 *
 * ## 为什么不再有开关
 *
 * 用户要求"把传送门取值关了"。既然我们不再从它那里取任何内容，
 * 剩下的唯一动作就是压制它的浮窗，这件事没有"关掉"的语义 ——
 * 关掉就等于让系统胶囊重新盖住我们的面板。
 */
object PortalSuppressHooks {

    /**
     * 传送门所在包名，也是 LSPosed 作用域要勾选的包。
     *
     * ## 别再写成 com.miui.contentcatcher
     * 那是另一个系统应用（ContentCatcherOS4），里面**没有**
     * `BaseFloatView`。浮窗基类在 com.miui.contentextension
     * （MIUIContentExtension.apk）里。包名写错的表现是
     * "模块日志一行都没有"，而不是报错。
     */
    const val PORTAL_PACKAGE = "com.miui.contentextension"

    /** 所有传送门浮窗的基类：`TaplusMainFloatView` / `TaplusSplashFloatView` 都继承它。 */
    private const val FLOAT_BASE_CLASS =
        "com.miui.contentextension.text.floatview.BaseFloatView"

    /**
     * 安装压制钩子。
     *
     * @return 装上的钩子数量；0 表示这个 ROM 上找不到浮窗基类
     */
    fun install(module: XposedModule, classLoader: ClassLoader): Int {
        PortalLog.attach(module)

        val floatBase = runCatching {
            Class.forName(FLOAT_BASE_CLASS, false, classLoader)
        }.getOrNull() ?: run {
            PortalLog.w("BaseFloatView not found, nothing to suppress")
            return 0
        }

        val addToWindow = floatBase.declaredMethods.firstOrNull {
            it.name == "addToWindow"
        }?.apply { isAccessible = true } ?: run {
            PortalLog.w("addToWindow not found in ${floatBase.name}")
            return 0
        }

        module.hook(addToWindow).intercept { chain ->
            /*
             * 用 i 级日志把类名打出来。
             *
             * 需要确认到底压掉了哪些类：Splash 加载圈和主胶囊是两个
             * 不同的子类，只压其中一个的表现是"原生图标还在"。
             */
            PortalLog.i("suppressed ${chain.thisObject.javaClass.simpleName}.addToWindow")
            null
        }

        PortalLog.i("portal suppress hook installed (float window only)")
        return 1
    }
}
