package dev.roy.applibrary.lsp

import android.content.Context
import android.graphics.BlendMode
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.View
import dev.roy.applibrary.lsp.compat.ModernReflect
import java.lang.reflect.Method

/**
 * Top background blur for the standalone category page (v2.3.0 Performance & Thermal Fix).
 *
 * Why previous versions caused severe GPU/CPU heat and frame drops:
 * 1. `setWillNotDraw(false)` + overriding `onDraw(canvas)` on a view with an Oplus background
 *    `RenderEffect` forced HWUI to re-record the view's DisplayList and re-sample the background
 *    blur texture on every invalidation! Because `OplusViewBackgroundRenderEffect` operates on
 *    the View's background RenderNode, `setWillNotDraw(true)` is the hardware-accelerated path.
 * 2. Calling `warmUpBlur()` on every pre-draw / touch event previously bypassed the `appliedStart`
 *    / `appliedWidth` / `appliedHeight` cache when `force = true` was used, re-invoking JNI
 *    `setBackgroundRenderEffect` hundreds of times per second!
 *    Now `warmUpBlur()` is strictly idempotent (`force = false`): it only calls JNI when the
 *    view dimensions or `fadeStart` actually changed or after `onDetachedFromWindow()`.
 */
internal class LauncherCategoryTopBlur(context: Context) : View(context) {
    private var disabled = false
    private var fadeStart = 0
    private var appliedStart = -1
    private var appliedWidth = -1
    private var appliedHeight = -1

    private var cachedSetter: Method? = null
    private var setterResolved = false
    private var cachedEffect: RenderEffect? = null
    private var cachedEffectStart = -1
    private var cachedEffectWidth = -1
    private var cachedEffectHeight = -1

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isClickable = false
        isFocusable = false
        setBackgroundColor(Color.TRANSPARENT)
        setWillNotDraw(true)
    }

    private fun resolveSetter(): Method? {
        if (setterResolved) return cachedSetter
        setterResolved = true
        cachedSetter = runCatching {
            val bridge = ModernReflect.findClass("com.oplus.view.OplusViewBackgroundRenderEffect", context.classLoader)
            bridge.declaredMethods.firstOrNull { it.name == "setBackgroundRenderEffect" && it.parameterCount == 2 }
                ?.apply { isAccessible = true }
        }.getOrNull()
        return cachedSetter
    }

    fun updateFade(start: Int) {
        val clamped = start.coerceAtLeast(0)
        if (fadeStart == clamped && appliedStart == clamped && appliedWidth == width && appliedHeight == height) return
        fadeStart = clamped
        applyEffect(force = false)
    }

    /**
     * Strictly idempotent warm-up: only binds the RenderEffect if not yet bound for the current
     * `(fadeStart, width, height)`. Zero redundant JNI calls!
     */
    fun warmUpBlur() {
        applyEffect(force = false)
    }

    fun invalidateBlur() {
        appliedStart = -1
        appliedWidth = -1
        appliedHeight = -1
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyEffect(force = true)
    }

    override fun onDetachedFromWindow() {
        runCatching {
            resolveSetter()?.invoke(null, null, this)
        }
        invalidateBlur()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw || h != oldh) {
            applyEffect(force = false)
        }
    }

    private fun applyEffect(force: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (disabled || width <= 0 || height <= 0) return
        if (!force && appliedStart == fadeStart && appliedWidth == width && appliedHeight == height) return
        runCatching {
            val setter = resolveSetter() ?: error("OplusViewBackgroundRenderEffect.setBackgroundRenderEffect not found")
            val effect = if (cachedEffect != null &&
                cachedEffectStart == fadeStart &&
                cachedEffectWidth == width &&
                cachedEffectHeight == height
            ) {
                cachedEffect!!
            } else {
                val mask = LinearGradient(
                    0f,
                    fadeStart.coerceAtMost(height - 1).toFloat(),
                    0f,
                    height.toFloat(),
                    Color.BLACK,
                    Color.TRANSPARENT,
                    Shader.TileMode.CLAMP,
                )
                val radius = (24f * resources.displayMetrics.density).coerceAtLeast(1f)
                val blur = RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)
                RenderEffect.createBlendModeEffect(
                    blur,
                    RenderEffect.createShaderEffect(mask),
                    BlendMode.DST_IN,
                ).also {
                    cachedEffect = it
                    cachedEffectStart = fadeStart
                    cachedEffectWidth = width
                    cachedEffectHeight = height
                }
            }
            setter.invoke(null, effect, this)
            appliedStart = fadeStart
            appliedWidth = width
            appliedHeight = height
        }.onFailure {
            disabled = true
            HookLog.w("LauncherCategoryPage", "Top background blur unavailable", it)
        }
    }
}
