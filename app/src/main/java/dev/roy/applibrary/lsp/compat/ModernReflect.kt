package dev.roy.applibrary.lsp.compat

import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method

internal object ModernReflect {
    fun findClass(name: String, loader: ClassLoader?): Class<*> =
        Class.forName(name, false, loader)

    fun findClassIfExists(name: String, loader: ClassLoader?): Class<*>? =
        runCatching { Class.forName(name, false, loader) }.getOrNull()

    fun findField(clazz: Class<*>, name: String): Field {
        var current: Class<*>? = clazz
        while (current != null) {
            try {
                return current.getDeclaredField(name).apply { isAccessible = true }
            } catch (_: NoSuchFieldException) {
                current = current.superclass
            }
        }
        throw NoSuchFieldException("${clazz.name}#$name")
    }

    fun getObjectField(instance: Any, name: String): Any? =
        findField(instance.javaClass, name).get(instance)

    fun setObjectField(instance: Any, name: String, value: Any?) {
        findField(instance.javaClass, name).set(instance, value)
    }

    fun findMethodExact(clazz: Class<*>, name: String, paramTypes: Array<Class<*>>): Method {
        var current: Class<*>? = clazz
        while (current != null) {
            try {
                return current.getDeclaredMethod(name, *paramTypes).apply { isAccessible = true }
            } catch (_: NoSuchMethodException) {
                current = current.superclass
            }
        }
        throw NoSuchMethodException("${clazz.name}#$name")
    }

    private fun findBestMethod(clazz: Class<*>, name: String, args: Array<out Any?>): Method {
        var current: Class<*>? = clazz
        while (current != null) {
            val match = current.declaredMethods.firstOrNull { m ->
                m.name == name && m.parameterCount == args.size &&
                    m.parameterTypes.indices.all { i ->
                        val arg = args[i]
                        val param = m.parameterTypes[i]
                        if (arg == null) !param.isPrimitive
                        else wrapPrimitive(param).isAssignableFrom(arg.javaClass)
                    }
            }
            if (match != null) return match.apply { isAccessible = true }
            current = current.superclass
        }
        throw NoSuchMethodException("${clazz.name}#$name/${args.size}")
    }

    fun callMethod(instance: Any?, name: String, vararg args: Any?): Any? {
        requireNotNull(instance) { "Cannot call $name on null instance" }
        return findBestMethod(instance.javaClass, name, args).invoke(instance, *args)
    }

    fun callStaticMethod(clazz: Class<*>, name: String, vararg args: Any?): Any? =
        findBestMethod(clazz, name, args).invoke(null, *args)

    fun newInstance(clazz: Class<*>, vararg args: Any?): Any {
        val ctor: Constructor<*> = clazz.declaredConstructors.firstOrNull { c ->
            c.parameterCount == args.size &&
                c.parameterTypes.indices.all { i ->
                    val arg = args[i]
                    val param = c.parameterTypes[i]
                    if (arg == null) !param.isPrimitive
                    else wrapPrimitive(param).isAssignableFrom(arg.javaClass)
                }
        } ?: throw NoSuchMethodException("${clazz.name}.<init>/${args.size}")
        ctor.isAccessible = true
        return ctor.newInstance(*args)
    }

    private fun wrapPrimitive(type: Class<*>): Class<*> = when (type) {
        Boolean::class.javaPrimitiveType -> java.lang.Boolean::class.java
        Int::class.javaPrimitiveType -> java.lang.Integer::class.java
        Long::class.javaPrimitiveType -> java.lang.Long::class.java
        Float::class.javaPrimitiveType -> java.lang.Float::class.java
        Double::class.javaPrimitiveType -> java.lang.Double::class.java
        Byte::class.javaPrimitiveType -> java.lang.Byte::class.java
        Short::class.javaPrimitiveType -> java.lang.Short::class.java
        Char::class.javaPrimitiveType -> java.lang.Character::class.java
        else -> type
    }
}
