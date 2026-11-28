package dev.roy.shelf.route3lab

import android.os.Bundle
import android.os.Handler
import android.os.Parcel
import android.os.ResultReceiver
import android.content.Context
import java.lang.ref.WeakReference

/** Standard framework Binder reply, scoped to one explicit request. No exported status provider. */
internal class LauncherReply(
    handler: Handler,
    context: Context,
    private val issued: Long,
    activity: LabActivity,
) : ResultReceiver(handler) {
    private val app = context.applicationContext
    private val activity = WeakReference(activity)

    fun transport(): ResultReceiver {
        val parcel = Parcel.obtain()
        return try {
            writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            ResultReceiver.CREATOR.createFromParcel(parcel)
        } finally { parcel.recycle() }
    }

    override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
        val prefs = app.getSharedPreferences("last_request", Context.MODE_PRIVATE)
        if (prefs.getLong("issued", 0) != issued) return
        val text = when (resultCode) {
            1 -> "桌面已收到请求，正在核对窗口。"
            2 -> "页面已挂载，请以实际桌面画面确认。"
            3 -> "页面已关闭。"
            4 -> "桌面版本不匹配。"
            5 -> "请求认证失败或已过期，请重新打开资源库。"
            6 -> "桌面尚未获得焦点，请回到普通桌面后再打开。"
            7 -> "桌面窗口、模式或挂载检查失败。"
            8 -> "桌面收到请求后发生异常。"
            9 -> "桌面收到请求，但 Android 没有确认调用方是 Shelf。"
            10 -> "桌面收到时，请求已超过有效期。"
            11 -> "桌面已处理过这次请求，或请求标识无效。"
            12 -> "打开期间桌面发生切换，本次打开已取消。"
            else -> return
        }
        prefs.edit().putString("status", text).apply()
        activity.get()?.showReply(issued, text)
    }
}
