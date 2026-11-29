package dev.roy.applibrary.lsp.compat

import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Executable
import java.util.concurrent.ConcurrentHashMap

internal object ModernHookRegistry {
    private val handles = ConcurrentHashMap<String, XposedInterface.MethodUnhooker<*>>()

    fun installFast(key: String, member: Executable, hooker: XposedInterface.Hooker) {
        handles.remove(key)?.unhook()
        val handle = ModernHookRuntime.requireModule().hook(member).intercept(hooker)
        handles[key] = handle
    }

    fun unhookPrefix(prefix: String) {
        val keys = handles.keys.filter { it.startsWith(prefix) }
        for (key in keys) {
            handles.remove(key)?.unhook()
        }
    }
}
