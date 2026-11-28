package com.android.launcher

import android.os.Bundle
import android.view.MotionEvent

/** A declaration-only host. These methods are never executed by the registration test. */
class Launcher {
    fun onNewIntent(intent: android.content.Intent?) = Unit
    fun onCreate(state: Bundle?) = Unit
    fun onResume() = Unit
    fun onPause() = Unit
    fun onBackPressed() = Unit
    fun dispatchTouchEvent(event: MotionEvent?): Boolean = false
}
