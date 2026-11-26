package dev.roy.applibrary.lsp

import android.graphics.Rect
import android.view.View

/** getGlobalVisibleRect is root-relative, while MotionEvent.rawX/Y is in screen space. */
internal fun View.screenVisibleRect(): Rect? {
    if (!isAttachedToWindow) return null
    val rect = Rect()
    if (!getGlobalVisibleRect(rect)) return null
    val origin = IntArray(2)
    rootView.getLocationOnScreen(origin)
    rect.offset(origin[0], origin[1])
    return rect
}
