package dev.roy.shelf.route3lab

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModuleInterface
import java.lang.reflect.Executable
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class HostEntryRegistrationTest {
    private class Framework {
        val hooks = mutableListOf<Executable>()
        val removed = mutableListOf<Executable>()
        val messages = mutableListOf<String>()
        var failMethod: String? = null

        val api: XposedInterface = fake(XposedInterface::class.java) { name, args ->
            when (name) {
                "log" -> { messages += args[2] as String; null }
                "hook" -> {
                    val member = args[0] as Executable
                    if (member.name == failMethod) error("registration refused")
                    fake(XposedInterface.HookBuilder::class.java) { action, _ ->
                        check(action == "intercept")
                        hooks += member
                        fake(XposedInterface.HookHandle::class.java) { operation, _ ->
                            when (operation) {
                                "unhook" -> { removed += member; null }
                                "getExecutable" -> member
                                else -> error(operation)
                            }
                        }
                    }
                }
                else -> error(name)
            }
        }
    }

    private fun ready(packageName: String = LabRequest.LAUNCHER): XposedModuleInterface.PackageReadyParam =
        fake(XposedModuleInterface.PackageReadyParam::class.java) { name, _ ->
            when (name) {
                "getPackageName" -> packageName
                "getClassLoader", "getDefaultClassLoader" -> javaClass.classLoader
                "isFirstPackage" -> false // A preloaded package still needs its hooks.
                else -> error(name)
            }
        }

    @Test fun actualEntryRegistersBeforeAnyApplicationExists() {
        val framework = Framework()
        val entry = HostLabEntry()
        entry.attachFramework(framework.api, {})
        entry.onPackageReady(ready())
        // Application.getProcessName() is an unimplemented Android stub in this JVM. Calling it
        // from the real callback would fail this test before any hook can be installed.
        assertEquals(setOf("onNewIntent", "onCreate", "onResume", "onPause", "onBackPressed", "dispatchTouchEvent"),
            framework.hooks.map { it.name }.toSet())
        assertEquals(6, framework.hooks.size)
        assertTrue(framework.messages.any { it.startsWith("Launcher entry installed") })
        entry.onPackageReady(ready())
        assertEquals(6, framework.hooks.size)
    }

    @Test fun aPartialRegistrationFailureRollsBackAndCanRegisterOnNextReadyEvent() {
        val framework = Framework().apply { failMethod = "dispatchTouchEvent" }
        val entry = HostLabEntry()
        entry.attachFramework(framework.api, {})
        entry.onPackageReady(ready())
        assertEquals(framework.hooks, framework.removed)
        assertEquals(2, framework.removed.size)
        framework.failMethod = null
        entry.onPackageReady(ready())
        assertEquals(8, framework.hooks.size)
        assertTrue(framework.messages.any { it.startsWith("Launcher entry installed") })
    }

    @Test fun unrelatedPackageDoesNotRegisterHooks() {
        val framework = Framework()
        val entry = HostLabEntry()
        entry.attachFramework(framework.api, {})
        entry.onPackageReady(ready("android"))
        assertTrue(framework.hooks.isEmpty())
    }

    companion object {
        private fun <T> fake(type: Class<T>, call: (String, Array<out Any?>) -> Any?): T =
            type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
                call(method.name, args ?: emptyArray())
            })
    }
}
