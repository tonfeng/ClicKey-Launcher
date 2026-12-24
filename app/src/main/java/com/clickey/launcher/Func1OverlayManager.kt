package com.clickey.launcher

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.content.ContextCompat

object Func1OverlayManager {
    private var overlayView: View? = null
    private var windowManager: WindowManager? = null

    fun show(context: Context) {
        if (overlayView != null) return
        try {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            windowManager = wm

            val sizePx = dpToPx(context, 8f)
            val color = ContextCompat.getColor(context, android.R.color.holo_red_light)
            val drawable = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
            val view = View(context).apply {
                background = drawable
            }

            // 读取锁图标中心坐标，换算成"距右/距底"偏移，与 overlay 坐标系对齐
            val lockCenter = Func1State.lockCenterPx.value
            val screenW = context.resources.displayMetrics.widthPixels
            val screenH = context.resources.displayMetrics.heightPixels

            val params = WindowManager.LayoutParams(
                sizePx,
                sizePx,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else
                    WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.END
                if (lockCenter != null) {
                    // 锁图标距右边 = screenW - lockX，红点放其左边再加 12dp
                    val lockDistRight = screenW - lockCenter.first
                    val lockDistBottom = screenH - lockCenter.second
                    x = lockDistRight + dpToPx(context, 11f)
                    y = lockDistBottom - dpToPx(context, 5f)
                } else {
                    x = dpToPx(context, 30f)
                    y = dpToPx(context, 40f)
                }
            }

            wm.addView(view, params)
            overlayView = view
        } catch (_: Throwable) {
        }
    }

    fun hide() {
        val view = overlayView ?: return
        val wm = windowManager ?: return
        overlayView = null
        windowManager = null
        try { wm.removeView(view) } catch (_: Exception) {}
    }

    private fun dpToPx(context: Context, dp: Float): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, dp,
            context.resources.displayMetrics
        ).toInt()
    }
}
