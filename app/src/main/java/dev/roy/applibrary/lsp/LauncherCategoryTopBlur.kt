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
import java.lang.reflect.Modifier

// This is the search-area blur, not the wallpaper depth or the folder backdrop.
internal class LauncherCategoryTopBlur(context: Context) : View(context) {
    private var attempts = 0
    private var boundEffect: RenderEffect? = null
    private var fadeStart = 0
    private var cachedStart = -1
    private var cachedWidth = -1
    private var cachedHeight = -1
    private var cachedEffect: RenderEffect? = null

    private val setBgEffectMethod: Method? by lazy {
        runCatching {
            val bridge = ModernReflect.findClass("com.oplus.view.OplusViewBackgroundRenderEffect", context.classLoader)
            bridge.declaredMethods.single {
                Modifier.isStatic(it.modifiers) && it.name == "setBackgroundRenderEffect" &&
                    it.parameterTypes.contentEquals(arrayOf(RenderEffect::class.java, View::class.java))
            }.apply { isAccessible = true }
        }.onFailure { HookLog.w("LauncherCategoryPage", "Top blur bridge unavailable", it) }.getOrNull()
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isClickable = false
        isFocusable = false
        setBackgroundColor(Color.TRANSPARENT)
        setWillNotDraw(false)
    }

    fun updateFade(start: Int) {
        fadeStart = start.coerceAtLeast(0)
        applyEffect()
    }

    fun warmUpBlur(rebind: Boolean = false) {
        if (rebind) {
            // The vendor Surface can change across a return without detaching this View.
            boundEffect = null
            attempts = 0
        }
        applyEffect()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attempts = 0
        applyEffect()
    }

    override fun onDetachedFromWindow() {
        if (boundEffect != null) runCatching { setBgEffectMethod?.invoke(null, null, this) }
        boundEffect = null
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyEffect()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.TRANSPARENT)
    }

    private fun applyEffect() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !isAttachedToWindow || width <= 0 || height <= 0) return
        val method = setBgEffectMethod ?: return
        val dimsChanged = cachedStart != fadeStart || cachedWidth != width || cachedHeight != height || cachedEffect == null
        if (dimsChanged) attempts = 0
        if ((!dimsChanged && boundEffect === cachedEffect) || attempts >= 2) return
        runCatching {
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
            boundEffect = effect
            attempts = 0
        }.onFailure {
            attempts++
            HookLog.w("LauncherCategoryPage", "Top background blur binding failed", it)
        }
    }
}
