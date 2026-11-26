package dev.roy.applibrary.lsp.route2

import android.content.Context
import dev.roy.applibrary.lsp.FeatureConfig
import dev.roy.applibrary.lsp.compat.ModernHookRegistry
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Field

/** Let the exact standard-mode OEM loader publish its own snapshot to the ORIGINAL store.
 * No ui-thread enumeration, direct store writes, mode substitution, palette parsing, or extra model. */
internal object Route2StandardModel {
    fun install(loader: ClassLoader, prefix: String) {
        val standard = loader.loadClass("com.android.launcher3.model.OplusStandardLoaderResults")
        val base = standard.superclass
        val gate = base.getDeclaredMethod("shouldBindAllAppsForTaskbar")
        val pre = standard.getDeclaredMethod("preBindAllApps")
        val app = field(standard, "mApp")
        val ctx = app.type.getMethod("getContext")
        val bg = field(standard, "mBgAllAppsList")
        val items = field(bg.type, "data")
        val eligible = loader.loadClass("com.android.common.config.FeatureOption").getMethod("isNeedShowDrawerCategory")
        val map = loader.loadClass("com.android.launcher3.allapps.categoryfolder.CategoryMoveHelper")
            .getMethod("loadCategoryMapFromDatabase", Context::class.java, Boolean::class.javaPrimitiveType)
        val assets = loader.loadClass("s2.l")
        val singleton = assets.getDeclaredMethod("q", Context::class.java)
        val project = assets.getDeclaredMethod("z", ArrayList::class.java)
        fun contextFor(receiver: Any?): Context? {
            if (!FeatureConfig.enabled || receiver?.javaClass !== standard) return null
            return runCatching {
                val c = ctx.invoke(app.get(receiver)) as Context
                c.takeIf { it.packageName == "com.android.launcher" && it.packageManager.getPackageInfo(it.packageName,0).longVersionCode == 170030012L && eligible.invoke(null) == true }
            }.getOrNull()
        }
        ModernHookRegistry.installFast(prefix + "ModelGate", gate, XposedInterface.Hooker { chain ->
            val original = chain.proceed() as Boolean
            original || contextFor(chain.thisObject) != null
        })
        ModernHookRegistry.installFast(prefix + "ModelCategories", pre, XposedInterface.Hooker { chain ->
            val result = chain.proceed()
            val c = contextFor(chain.thisObject)
            // Same loader phase and two classification operations as OEM drawer preBindAllApps.
            if (c != null) runCatching {
                val list = items.get(bg.get(chain.thisObject)) as ArrayList<*>
                if (list.isNotEmpty()) { map.invoke(null,c,false); project.invoke(singleton.invoke(null,c),list) }
            }.onFailure { dev.roy.applibrary.lsp.HookLog.w("Shelf.Route2", "Native category preparation unavailable",it) }
            result
        })
    }
    private fun field(type: Class<*>, name: String): Field = generateSequence(type) { it.superclass }
        .firstNotNullOf { cls -> cls.declaredFields.firstOrNull { it.name == name } }.apply { isAccessible = true }
}
