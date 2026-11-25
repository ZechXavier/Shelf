package dev.roy.applibrary.lsp.compat

import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Executable
import java.util.concurrent.ConcurrentHashMap

/** Owns hook handles so install-time failures can roll back (shim, from ONEXTBox). */
internal object ModernHookRegistry {
    private val handles = ConcurrentHashMap<String, XposedInterface.HookHandle>()

    fun installFast(
        key: String,
        executable: Executable,
        hooker: XposedInterface.Hooker,
    ): XposedInterface.HookHandle {
        handles[key]?.let { return it }
        val installed = ModernHookRuntime.requireModule().hook(executable)
            .setId(key)
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept(hooker)
        return handles.putIfAbsent(key, installed)?.also { installed.unhook() } ?: installed
    }

    fun unhookPrefix(prefix: String): Int {
        val keys = handles.keys.filter { it.startsWith(prefix) }
        keys.forEach { handles.remove(it)?.unhook() }
        return keys.size
    }
}
