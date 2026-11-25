package dev.roy.applibrary.lsp

import android.content.pm.ApplicationInfo
import android.util.AtomicFile
import org.json.JSONObject
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.FieldData
import org.luckypray.dexkit.result.MethodData
import org.luckypray.dexkit.wrap.DexField
import org.luckypray.dexkit.wrap.DexMethod
import java.io.File
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Metadata belongs to the host APK, not to its displayed version or obfuscated names. */
internal object LauncherDexResolver {
    private const val SCHEMA = 2
    // Standalone module only supports ColorOS 17 (see BUILD_NOTES.md H5).
    private const val ADAPTATION = "ColorOs17"
    private data class Binding(val path: String, val fingerprint: String, val generation: Int,
        val file: File?, val targets: JSONObject, val resolved: MutableMap<String, WeakReference<Any>> = mutableMapOf())
    private val bindings = WeakHashMap<ClassLoader, Binding>()

    @Synchronized fun bind(loader: ClassLoader, path: String, cacheDirectory: File? = hostCacheDirectory()) {
        val generation = 0 // standalone module: no developer dex-cache generation key
        val fingerprint = ApkDexSession.fingerprint(path)
        val previous = bindings[loader]
        if (previous?.fingerprint == fingerprint && previous.generation == generation) return
        val file = cacheDirectory?.let { File(it, "onextbox-launcher-targets.json") }
        val saved = file?.takeIf(File::isFile)?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
        val targets = if (saved?.optInt("schema") == SCHEMA && saved.optString("apk") == fingerprint &&
            saved.optInt("generation") == generation &&
            saved.optLong("moduleBuild") == dev.roy.applibrary.BuildConfig.APP_BUILD_TIMESTAMP &&
            saved.optString("adaptation") == ADAPTATION)
            saved.optJSONObject("targets") ?: JSONObject() else JSONObject()
        bindings[loader] = Binding(path, fingerprint, generation, file, targets)
    }

    internal fun fingerprint(apk: File): String = DexDescriptorStore.fingerprint(apk)

    private fun hostCacheDirectory(): File? = runCatching {
        val thread = HostClassLookup.load("android.app.ActivityThread").getMethod("currentActivityThread").invoke(null)
            ?: return null
        val bound = dev.roy.applibrary.lsp.compat.ModernReflect.getObjectField(thread, "mBoundApplication") ?: return null
        val info = dev.roy.applibrary.lsp.compat.ModernReflect.getObjectField(bound, "appInfo") as? ApplicationInfo
            ?: return null
        if (info.packageName != "com.android.launcher") return null
        File(info.dataDir, "code_cache")
    }.getOrNull()

    @Synchronized fun <T> scan(loader: ClassLoader, action: (DexKitBridge) -> T): T {
        val binding = requireNotNull(bindings[loader]) { "Launcher APK was not bound" }
        return ApkDexSession.withSession(binding.path, threadCount = 1) { open -> action(open()) }
    }

    @Synchronized private fun <T : Any> resolve(loader: ClassLoader, key: String,
        query: (DexKitBridge) -> String, load: (String) -> T): T {
        val binding = requireNotNull(bindings[loader]) { "Launcher APK was not bound" }
        @Suppress("UNCHECKED_CAST")
        binding.resolved[key]?.get()?.let { return it as T }
        binding.targets.optString(key).takeIf(String::isNotEmpty)?.let { descriptor ->
            runCatching { load(descriptor) }.getOrNull()?.let { result ->
                binding.resolved[key] = WeakReference(result)
                return result
            }
            binding.targets.remove(key)
        }
        val descriptor = scan(loader, query)
        val result = load(descriptor)
        binding.resolved[key] = WeakReference(result)
        binding.targets.put(key, descriptor)
        binding.file?.let { file -> runCatching {
            file.parentFile?.mkdirs()
            val atomic = AtomicFile(file)
            val stream = atomic.startWrite()
            try {
                stream.write(JSONObject().put("schema", SCHEMA).put("apk", binding.fingerprint)
                    .put("generation", binding.generation).put("moduleBuild", dev.roy.applibrary.BuildConfig.APP_BUILD_TIMESTAMP)
                    .put("adaptation", ADAPTATION)
                    .put("targets", binding.targets).toString().toByteArray())
                atomic.finishWrite(stream)
            } catch (error: Throwable) { atomic.failWrite(stream); throw error }
        }.onFailure { HookLog.w("LauncherTargets", "Unable to persist launcher metadata", it) } }
        HookLog.i("LauncherTargets", "$key resolved: $descriptor")
        return result
    }

    fun type(loader: ClassLoader, key: String, query: (DexKitBridge) -> String): Class<*> =
        resolve(loader, "type:$key", query) { HostClassLookup.load(it, false, loader) }

    fun method(loader: ClassLoader, key: String, query: (DexKitBridge) -> MethodData): Method =
        resolve(loader, "method:$key", { query(it).descriptor }) {
            DexMethod(it).getMethodInstance(loader).apply { isAccessible = true }
        }

    fun field(loader: ClassLoader, key: String, query: (DexKitBridge) -> FieldData): Field =
        resolve(loader, "field:$key", { query(it).descriptor }) {
            DexField(it).getFieldInstance(loader).apply { isAccessible = true }
        }
}
