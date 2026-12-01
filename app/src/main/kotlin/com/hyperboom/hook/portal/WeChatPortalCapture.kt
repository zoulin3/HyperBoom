package com.hyperboom.hook.portal

import android.content.Context
import android.os.SystemClock
import com.hyperboom.capture.PortalRoutingPolicy
import com.hyperboom.capture.NativePortalEventReader
import com.hyperboom.capture.PortalNativeEndpoint
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method

/** Native WeChat/QQ capture at the actual Binder callback, ahead of native busy/keyboard/
 * presentation gates. All staged data still passes our root/password/gesture publication checks.
 * Missing callbacks can request a rate-limited listener refresh, never a WeChat/QQ restart.
 */
object WeChatPortalCapture {
    const val WECHAT_PACKAGE = PortalRoutingPolicy.WECHAT
    const val QQ_PACKAGE = PortalRoutingPolicy.QQ
    private const val SERVICE_CLASS = "com.miui.contentextension.services.TextContentExtensionService"
    @Volatile private var installed = false
    private val incomingMethods = mutableSetOf<Method>()
    private val insideIncoming = ThreadLocal<Boolean>()

    fun install(module: XposedModule, classLoader: ClassLoader): Int {
        val instrumentation = runCatching { Class.forName("android.app.Instrumentation", false, classLoader) }.getOrNull() ?: return 0
        val onCreate = findMethod(instrumentation, "callApplicationOnCreate", 1) ?: return 0
        module.hook(onCreate).intercept { chain ->
            val result = chain.proceed()
            val app = chain.args.firstOrNull() as? android.app.Application
            if (app != null) runCatching { installHooks(module, classLoader, app) }
                .onFailure { PortalLog.w("Portal capture deferred install failed", it) }
            result
        }
        PortalLog.i("Portal capture bootstrap installed sources=WeChat,QQ")
        return 1
    }

    @Synchronized
    private fun installHooks(module: XposedModule, loader: ClassLoader, app: Context): Int {
        if (installed) return 0
        val cls = runCatching { Class.forName(SERVICE_CLASS, false, loader) }.getOrNull() ?: return 0
        var count = 0
        // Keep the old onPick entrypoints as a compatibility fallback; no duplicate relay
        // while the same event is synchronously proceeding through the Binder listener.
        for (name in listOf("onPickText", "onPickImage")) {
            val method = findMethod(cls, name, 1) ?: continue
            module.hook(method).intercept { chain ->
                val event = chain.args.firstOrNull()
                if (insideIncoming.get() != true) runCatching { captureNativeEvent(event, name == "onPickImage", app) }
                    .onFailure { PortalLog.w("Portal native event capture failed method=$name", it) }
                chain.proceed()
            }
            count++
        }
        // Native task starts set sIsTaskFinished=false. Cleanup also runs when proceed throws.
        // This only releases our suppressed WeChat/QQ tasks, never clipboard/other-app state.
        for (name in listOf("startPickTextTask", "startPickImageTask")) {
            val method = findMethod(cls, name, 0) ?: continue
            module.hook(method).intercept { chain ->
                try {
                    val result = chain.proceed()
                    result
                } finally {
                    runCatching { resetTaskFlag(chain.thisObject) }
                        .onFailure { PortalLog.w("Portal task flag reset failed", it) }
                }
            }
            count++
        }
        findMethod(cls, "onCreate", 0)?.let { method ->
            module.hook(method).intercept { chain ->
                runCatching { installIncoming(module, chain.thisObject, app) }
                    .onFailure { PortalLog.w("Portal incoming listener install failed", it) }
                (chain.thisObject as? Context)?.let { service ->
                    runCatching { PortalRecoveryBridge.attach(service) }
                        .onFailure { PortalLog.w("Portal recovery bridge attach failed", it) }
                }
                chain.proceed()
            }
            count++
        }
        findMethod(cls, "onDestroy", 0)?.let { method ->
            module.hook(method).intercept { chain ->
                // Detach before native onDestroy unregisters the token, so a concurrent
                // refresh can never re-register a dead service's callback after cleanup.
                (chain.thisObject as? Context)?.let { PortalRecoveryBridge.detach(it) }
                chain.proceed()
            }
            count++
        }
        installed = count > 0
        PortalLog.i("Portal capture hooks installed=$count sources=WeChat,QQ early_native=true binder_first=true")
        return count
    }

    @Synchronized
    private fun installIncoming(module: XposedModule, service: Any, app: Context) {
        val callback = PortalNativeEndpoint.callback(service) ?: return
        val method = findMethod(callback.javaClass, "onContentReceived", 1) ?: return
        if (method in incomingMethods) return
        module.hook(method).intercept { chain ->
            val captured = runCatching { NativePortalEventReader.readAny(chain.args.firstOrNull()) }
                .onFailure { PortalLog.w("Portal incoming native read failed", it) }.getOrNull()
            if (captured == null) {
                chain.proceed()
            } else {
                runCatching { deliver(captured, app) }
                    .onFailure { PortalLog.w("Portal incoming relay failed", it) }
                val previous = insideIncoming.get()
                insideIncoming.set(true)
                try { chain.proceed() } finally {
                    if (previous == null) insideIncoming.remove() else insideIncoming.set(previous)
                }
            }
        }
        incomingMethods.add(method)
        PortalLog.i("Portal native Binder listener installed before onStartPick state gates")
    }

    private fun findMethod(type: Class<*>, name: String, count: Int): Method? =
        PortalNativeEndpoint.method(type, name, count)

    private fun captureNativeEvent(event: Any?, imageMode: Boolean, app: Context) {
        val captured = NativePortalEventReader.read(event, imageMode) ?: return
        deliver(captured, app)
    }

    private fun deliver(captured: NativePortalEventReader.Captured, app: Context) {
        val x = captured.point?.x ?: -1f
        val y = captured.point?.y ?: -1f
        val at = SystemClock.elapsedRealtime()
        val text = captured.text
        if (text != null) {
            WeChatPortalRelay.deliverText(app, text, captured.source, x, y, captured.bounds, at)
            PortalLog.i("Portal native text staged pkg=${captured.source} len=${text.length} rect=${captured.bounds}")
        } else if (captured.image && captured.bounds != null) {
            WeChatPortalRelay.deliverImage(app, captured.source, x, y, captured.bounds, at)
            PortalLog.i("Portal native image staged pkg=${captured.source} rect=${captured.bounds}")
        }
    }

    private fun resetTaskFlag(service: Any) { PortalNativeEndpoint.finishSuppressedTask(service) }
}
