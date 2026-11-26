package dev.roy.applibrary.lsp

import android.content.Context
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.View
import dev.roy.applibrary.lsp.compat.ModernReflect
import java.lang.reflect.Method

/**
 * Top background blur for the standalone category page.
 *
 * v1.1.0 Performance & Hitch Fix:
 * 1. Cached `OplusViewBackgroundRenderEffect` Class and `setBackgroundRenderEffect` Method at init
 *    instead of doing reflection lookups on every layout/return frame.
 * 2. Cached the constructed `RenderEffect` (Blur + LinearGradient Mask) and only rebuilds it when
 *    dimensions or `fadeStart` actually change.
 * 3. Synchronous re-binding on attach (`applyEffect(force = true)`) when width/height are already
 *    measured, eliminating the 1-frame `post {}` delay on returning from an app.
 */
internal class LauncherCategoryTopBlur(context: Context) : View(context) {
    private var disabled = false
    private var fadeStart = 0
    private var cachedStart = -1
    private var cachedWidth = -1
    private var cachedHeight = -1
    private var cachedEffect: RenderEffect? = null

    private val setBgEffectMethod: Method? by lazy {
        runCatching {
            val bridge = ModernReflect.findClass("com.oplus.view.OplusViewBackgroundRenderEffect", context.classLoader)
            bridge.declaredMethods.firstOrNull { it.name == "setBackgroundRenderEffect" && it.parameterCount == 2 }
                ?.apply { isAccessible = true }
        }.getOrNull()
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isClickable = false
        isFocusable = false
        setBackgroundColor(Color.TRANSPARENT)
        setWillNotDraw(false)
    }

    fun updateFade(start: Int) {
        val coerced = start.coerceAtLeast(0)
        if (fadeStart != coerced) {
            fadeStart = coerced
            applyEffect(force = false)
        } else if (cachedEffect == null) {
            applyEffect(force = false)
        }
    }

    /**
     * Re-bind the precomputed RenderEffect immediately to the window surface without
     * reallocating shaders unless dimensions changed.
     */
    fun warmUpBlur() {
        if (width > 0 && height > 0) {
            applyEffect(force = true)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (width > 0 && height > 0) {
            applyEffect(force = true)
        } else {
            post { applyEffect(force = true) }
        }
    }

    override fun onDetachedFromWindow() {
        runCatching {
            setBgEffectMethod?.invoke(null, null, this)
        }
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyEffect(force = false)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.TRANSPARENT)
    }

    private fun applyEffect(force: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (disabled || width <= 0 || height <= 0) return
        val dimsChanged = cachedStart != fadeStart || cachedWidth != width || cachedHeight != height || cachedEffect == null
        if (!dimsChanged && !force) return
        runCatching {
            val method = setBgEffectMethod ?: error("OplusViewBackgroundRenderEffect.setBackgroundRenderEffect not found")
            val effect = if (dimsChanged) {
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
                RenderEffect.createBlendModeEffect(blur, RenderEffect.createShaderEffect(mask), BlendMode.DST_IN).also {
                    cachedEffect = it
                    cachedStart = fadeStart
                    cachedWidth = width
                    cachedHeight = height
                }
            } else {
                cachedEffect!!
            }
            method.invoke(null, effect, this)
        }.onFailure {
            disabled = true
            HookLog.w("LauncherCategoryPage", "Top background blur unavailable", it)
        }
    }
}
