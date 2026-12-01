package com.hyperboom.capture

import java.lang.reflect.Field
import java.lang.reflect.Method

/** Native service endpoint reflection, isolated so its lifetime/ownership rules are testable. */
internal object PortalNativeEndpoint {
    fun method(type: Class<*>, name: String, count: Int): Method? {
        var current: Class<*>? = type
        while (current != null) {
            val level = current
            level.declaredMethods.firstOrNull { it.name == name && it.parameterCount == count }
                ?.let { it.isAccessible = true; return it }
            current = level.superclass
        }
        return null
    }

    private fun field(type: Class<*>, name: String): Field? {
        var current: Class<*>? = type
        while (current != null) {
            val level = current
            runCatching { level.getDeclaredField(name) }.getOrNull()
                ?.let { it.isAccessible = true; return it }
            current = level.superclass
        }
        return null
    }

    fun callback(service: Any): Any? = field(service.javaClass, "mCallback")?.get(service)

    /** Do not reset clipboard tasks or other apps; do not cancel/recycle native contents. */
    fun finishSuppressedTask(service: Any): Boolean {
        val type = service.javaClass
        if (field(type, "sIsClipboardViewShowing")?.get(service) == true) return false
        if (!PortalRoutingPolicy.supports(field(type, "sInjectorPackage")?.get(service) as? String)) return false
        val task = field(type, "sIsTaskFinished") ?: return false
        task.set(service, true)
        return true
    }

    /** Reuse the native token and callback. Always attempt registration even if unregistration fails. */
    fun refresh(service: Any, fixtureManager: Any? = null): Boolean {
        if (field(service.javaClass, "sIsClipboardViewShowing")?.get(service) == true) return false
        val token = field(service.javaClass, "mContentToken")?.get(service)
            ?: throw NoSuchFieldException("mContentToken")
        check(callback(service) != null) { "Native callback unavailable" }
        val register = method(service.javaClass, "registerContentListener", 0)
            ?: throw NoSuchMethodException("registerContentListener")
        val manager = fixtureManager ?: Class.forName("miui.contentcatcher.sdk.ContentCatcherManager", true,
            service.javaClass.classLoader).getMethod("getInstance").invoke(null)
        try {
            method(manager.javaClass, "unregisterContentListener", 1)?.invoke(manager, token)
        } finally {
            register.invoke(service)
        }
        finishSuppressedTask(service)
        return true
    }
}
