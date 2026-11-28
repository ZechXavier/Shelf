package dev.roy.applibrary.lsp.route3

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** UI-thread reader for the already active primary Launcher window on an audited firmware.
 * Evidence is a bounded identity snapshot, not first-Home/presentation or input-handoff proof.
 * No view bounds, paging, input hooks, lifecycle listeners, refresh or state writes live here. */
internal class Route3StandardHostRead private constructor(
    private val activity: Activity,
    private val api: Api,
) {
    private val decor = activity.window.decorView
    private val window = requireNotNull(decor.windowToken)
    private val slot = api.dragLayer.invoke(activity) as FrameLayout
    private val workspace = api.workspace.invoke(activity) as ViewGroup
    private val manager = requireNotNull(api.manager.invoke(activity))
    private val dragController = requireNotNull(api.dragController.invoke(activity))
    // Read existing fields, never getInstance()/getLauncherMode(), which may initialize objects.
    private val modeManager = requireNotNull(api.modeSingleton.get(null))
    private val modeIdentity = requireNotNull(api.modeImplementation.get(modeManager))
    private val modeValue = requireNotNull(api.currentMode(modeManager))
    private val owner = Any()
    private var reading = false

    data class Evidence(
        val window: Any,
        val slot: FrameLayout,
        val workspace: ViewGroup,
        val manager: Any,
        val sequence: Long,
        val modeIdentity: Any,
        val owner: Any,
    ) {
        fun sameOwnerAndSequence(other: Evidence): Boolean = owner === other.owner && window === other.window &&
            slot === other.slot && workspace === other.workspace && manager === other.manager &&
            modeIdentity === other.modeIdentity && sequence == other.sequence
    }

    /** Null means unavailable or unproved. Re-read at the actual operation boundary; a returned
     * snapshot grants no ongoing ownership. Holder keeps the Activity until explicitly released. */
    fun read(): Evidence? {
        if (Looper.myLooper() !== Looper.getMainLooper() || reading) return null
        reading = true
        return try {
            val sequence = api.sequence.invoke(manager) as Long
            if (!sameOwner() || !eligible()) return null
            val result = Evidence(window, slot, workspace, manager, sequence, modeIdentity, owner)
            // Calls above may have been intercepted by other modules. Recheck the captured
            // objects and blockers, then the navigation sequence after the last external read.
            if (!sameOwner() || !eligible() || !sameOwner() || api.sequence.invoke(manager) != sequence) null else result
        } catch (_: Exception) { null } catch (_: LinkageError) { null }
        finally { reading = false }
    }

    private fun sameOwner(): Boolean = !activity.isDestroyed && !activity.isFinishing && activity.hasWindowFocus() &&
        activity.window.decorView === decor && decor.isAttachedToWindow && decor.windowToken === window &&
        decor.windowVisibility == View.VISIBLE && slot.isAttachedToWindow && slot.windowToken === window &&
        slot.rootView === decor && workspace.isAttachedToWindow && workspace.windowToken === window &&
        workspace.rootView === decor && api.dragLayer.invoke(activity) === slot && api.workspace.invoke(activity) === workspace &&
        api.manager.invoke(activity) === manager && api.dragController.invoke(activity) === dragController &&
        api.modeSingleton.get(null) === modeManager && api.modeImplementation.get(modeManager) === modeIdentity &&
        api.currentMode(modeManager) === modeValue

    private fun eligible(): Boolean {
        val insets = decor.rootWindowInsets ?: return false
        return !insets.isVisible(WindowInsets.Type.ime()) && api.standard.invoke(modeManager) == true &&
            api.drawer.invoke(modeManager) == false && api.simple.invoke(modeManager) == false &&
            !api.changingMode(modeManager) && api.state.invoke(manager) === api.normal &&
            api.stable.invoke(manager, api.normal) == true && api.transitioning.invoke(manager) == false &&
            api.animationIdle(manager) && api.loading.invoke(activity) == false &&
            api.selecting.invoke(activity) == false && api.dragging.invoke(dragController) == false &&
            api.topOpen.invoke(null, activity) == null && api.attachedFolder.invoke(null, activity) == null &&
            api.attachedCategory.invoke(null, activity) == null
    }

    private enum class Profile(val version: Long, val modeClass: String, val singleton: String,
                               val modeImplementation: String, val implementationType: String) {
        V17312(170030012L, "com.android.launcher.mode.LauncherModeManager", "sInstance", "mAbsLauncherMode", "com.android.launcher.mode.a"),
        V1754(170050004L, "pp5", "z", "u", "y"),
    }

    private class Api(loader: ClassLoader, launcher: Class<*>, profile: Profile) {
        private val states = loader.loadClass("com.android.launcher3.LauncherState")
        private val baseState = loader.loadClass("com.android.launcher3.statemanager.BaseState")
        private val managerType = loader.loadClass("com.android.launcher3.statemanager.StateManager")
        private val modes = loader.loadClass(profile.modeClass)
        private val modeEnum = loader.loadClass("com.android.launcher.mode.LauncherMode")
        private val modern = profile == Profile.V1754
        private val floating = loader.loadClass("com.android.launcher3.AbstractFloatingView")
        private val activityContext = loader.loadClass("com.android.launcher3.views.ActivityContext")
        val dragLayer = exact(launcher, "getDragLayer", loader.loadClass("com.android.launcher3.OplusDragLayer"))
        val workspace = exact(launcher, "getWorkspace", loader.loadClass("com.android.launcher3.OplusWorkspace"))
        val manager = exact(launcher, "getStateManager", managerType)
        val dragController = exact(launcher, "getDragController", loader.loadClass("com.android.launcher3.dragndrop.OplusDragController"))
        val dragging = dragController.returnType.getMethod("isDragging")
        val loading = launcher.getMethod("isWorkspaceLoading")
        val selecting = launcher.getMethod("isAllAppsViewInSelectState")
        val modeSingleton = field(modes, profile.singleton, modes,
            if (modern) Modifier.PUBLIC or Modifier.STATIC or Modifier.VOLATILE
            else Modifier.PRIVATE or Modifier.STATIC or Modifier.VOLATILE)
        val modeImplementation = field(modes, profile.modeImplementation, loader.loadClass(profile.implementationType),
            if (modern) Modifier.PUBLIC else Modifier.PRIVATE)
        private val currentModeField = if (modern) field(modes, "t", modeEnum, Modifier.PUBLIC) else null
        private val currentModeMethod = if (modern) null else exact(modes, "getCurLauncherMode", modeEnum)
        private val modeChangingField = if (modern) field(modes, "v", Boolean::class.javaPrimitiveType!!, Modifier.PUBLIC) else null
        private val modeChangingMethod = if (modern) null else exact(modes, "isChangingMode", Boolean::class.javaPrimitiveType!!)
        val standard = exact(modes, if (modern) "o" else "isStandardMode", Boolean::class.javaPrimitiveType!!)
        val drawer = exact(modes, if (modern) "l" else "isInDrawerMode", Boolean::class.javaPrimitiveType!!)
        val simple = exact(modes, if (modern) "m" else "isInSimpleMode", Boolean::class.javaPrimitiveType!!)

        fun currentMode(owner: Any): Any? = if (modern) currentModeField!!.get(owner) else currentModeMethod!!.invoke(owner)
        fun changingMode(owner: Any): Boolean = if (modern) modeChangingField!!.getBoolean(owner)
            else modeChangingMethod!!.invoke(owner) != false

        val normal = requireNotNull(states.getField("NORMAL").get(null))
        val state = managerType.getMethod("getState")
        val sequence = managerType.getMethod("getSequenceId")
        val stable = managerType.getMethod("isInStableState", baseState)
        val transitioning = managerType.getMethod("isInTransition")
        private val userControlled = if (modern) null else managerType.getMethod("isUserControlledAnimationActive")
        private val animationType = if (modern) loader.loadClass("com.android.launcher3.statemanager.StateManager\$AnimationState") else null
        private val animation = animationType?.let { field(managerType, "mConfig", it, Modifier.PUBLIC or Modifier.FINAL) }
        private val playback = animationType?.let {
            field(it, "playbackController", loader.loadClass("com.android.launcher3.anim.AnimatorPlaybackController"), Modifier.PUBLIC)
        }
        private val multiAnimator = animationType?.let { field(it, "multiAnimatorSet", loader.loadClass("on6"), Modifier.PUBLIC) }

        fun animationIdle(owner: Any): Boolean {
            if (!modern) return userControlled!!.invoke(owner) == false
            // isInTransition covers currentAnimation but not OEM multi-animator or playback.
            val config = animation!!.get(owner) ?: return false
            return playback!!.get(config) == null && multiAnimator!!.get(config) == null
        }
        val topOpen = floating.getMethod("getTopOpenView", activityContext)
        val attachedFolder = floating.getMethod("getAnyFolder", activityContext)
        val attachedCategory = floating.getMethod("getAnyCategory", activityContext)
    }

    companion object {
        fun bindForLab(activity: Activity): Route3StandardHostRead? {
            if (Looper.myLooper() !== Looper.getMainLooper() || activity.isDestroyed || activity.isFinishing ||
                activity.packageName != "com.android.launcher") return null
            return try {
                val version = activity.packageManager.getPackageInfo(activity.packageName, 0).longVersionCode
                val profile = Profile.entries.singleOrNull { it.version == version } ?: return null
                val loader = activity.javaClass.classLoader ?: return null
                val launcher = loader.loadClass("com.android.launcher.Launcher")
                if (!launcher.isInstance(activity)) return null
                Route3StandardHostRead(activity, Api(loader, launcher, profile)).takeIf {
                    it.slot.javaClass.name == "com.android.launcher3.OplusDragLayer" && it.read() != null
                }
            } catch (_: Exception) { null } catch (_: LinkageError) { null }
        }

        private fun field(owner: Class<*>, name: String, expectedType: Class<*>, expectedModifiers: Int): Field =
            owner.getDeclaredField(name).apply {
                check(type === expectedType && modifiers == expectedModifiers)
                if (Modifier.isPrivate(expectedModifiers)) isAccessible = true
            }

        private fun exact(owner: Class<*>, name: String, returned: Class<*>): Method = owner.methods.single {
            it.name == name && it.parameterCount == 0 && it.returnType === returned && !it.isBridge &&
                Modifier.isPublic(it.modifiers) && !Modifier.isStatic(it.modifiers)
        }
    }
}
