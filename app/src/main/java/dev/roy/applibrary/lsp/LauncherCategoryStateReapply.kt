package dev.roy.applibrary.lsp

internal class LauncherCategoryStateReapply(private val owner: Class<*>) {
    private val boolean = Boolean::class.javaPrimitiveType!!
    private val int = Int::class.javaPrimitiveType!!
    private val methods = owner.declaredMethods.filter { it.name == "reapplyState" && it.returnType == Void.TYPE }
    // B8 fix (was .single{}): on some ROMs (e.g. PME110) the (boolean, int)
    // overload set differs and .single{} threw, killing the whole feature at
    // NativeApi construction time. Take the first match; null = unavailable.
    val method: java.lang.reflect.Method? = methods.firstOrNull { it.parameterCount == 0 }
        ?: methods.firstOrNull { it.parameterTypes.contentEquals(arrayOf(int, boolean)) }
        ?: methods.firstOrNull { it.parameterTypes.contentEquals(arrayOf(boolean)) }
        ?: methods.firstOrNull { it.parameterTypes.contentEquals(arrayOf(boolean, int)) }
    private val defaults: Array<Any>
        get() {
            val m = method ?: return emptyArray()
            return Array(m.parameterCount) { if (m.parameterTypes[it] == boolean) false else 0 }
        }

    fun invoke(manager: Any) {
        val m = method
        if (m == null) {
            HookLog.w("LauncherCategoryPage",
                "reapplyState not found on ${owner.name}; skipping state reapply (B8)")
            return
        }
        m.invoke(manager, *defaults)
    }
}
