package dev.roy.applibrary.lsp

import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.FieldData
import org.luckypray.dexkit.result.MethodData
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

internal object LauncherDexResolver {
    @Volatile
    private var sourceDir: String? = null
    private val methods = ConcurrentHashMap<String, Method>()
    private val fields = ConcurrentHashMap<String, Field>()
    private val types = ConcurrentHashMap<String, Class<*>>()

    fun bind(loader: ClassLoader, apkPath: String) {
        if (sourceDir != apkPath) {
            sourceDir = apkPath
            methods.clear()
            fields.clear()
            types.clear()
        }
    }

    private fun <T> withDex(block: (DexKitBridge) -> T): T {
        val path = requireNotNull(sourceDir) { "Launcher APK sourceDir not bound" }
        return DexThreadPolicy.allowDiskReads {
            ApkDexSession(path).use { session -> block(session.bridge) }
        }
    }

    fun type(loader: ClassLoader, key: String, finder: (DexKitBridge) -> String): Class<*> =
        types.getOrPut(key) {
            val className = withDex(finder)
            HostClassLookup.load(className, false, loader)
        }

    fun method(loader: ClassLoader, key: String, finder: (DexKitBridge) -> MethodData): Method =
        methods.getOrPut(key) {
            withDex(finder).getMethodInstance(loader).apply { isAccessible = true }
        }

    fun field(loader: ClassLoader, key: String, finder: (DexKitBridge) -> FieldData): Field =
        fields.getOrPut(key) {
            withDex(finder).getFieldInstance(loader).apply { isAccessible = true }
        }
}
