package com.ai.assistance.koisuru.musicdemo.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.WindowCompat

/**
 * Hosts the hidden passport WebView in its own tiny window instead of the
 * activity/dialog composition. On some devices (notably ColorOS with Vulkan
 * HWUI) placing a WebView inside the same window as Compose content stops that
 * window from drawing until it is recreated on pause/resume, which made the
 * desktop QR page appear blank until the app was backgrounded. A separate
 * window keeps the Compose login page responsible for its own drawing.
 *
 * While signing/polling the window is a 1x1 non-focusable, non-touchable
 * window (the same pattern qsyy uses with a 1x1 WebView). During the official
 * second verification it expands to full screen with a native cancel button.
 */
internal class QishuiSignerWindow(
    activity: Activity,
    onCancelVerification: () -> Unit,
) {
    val signer = QishuiWebSigner(activity)
    private val dialog = Dialog(activity, android.R.style.Theme_DeviceDefault_Light_NoActionBar)
    private val cancelButton: TextView
    private var closed = false

    init {
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val statusBarHeight = activity.resources
            .getIdentifier("status_bar_height", "dimen", "android")
            .takeIf { it > 0 }
            ?.let { activity.resources.getDimensionPixelSize(it) }
            ?: dp(44)

        val container = FrameLayout(activity)
        container.addView(
            signer.webView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        cancelButton = TextView(activity).apply {
            text = "取消验证"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(16), dp(9), dp(16), dp(9))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(22).toFloat()
                setColor(Color.argb(225, 34, 34, 40))
            }
            visibility = View.GONE
            setOnClickListener { onCancelVerification() }
        }
        val cancelParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END,
        ).apply {
            topMargin = statusBarHeight + dp(8)
            rightMargin = dp(12)
        }
        container.addView(cancelButton, cancelParams)

        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCancelable(false)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setContentView(container)
        dialog.window?.let { window ->
            WindowCompat.setDecorFitsSystemWindows(window, false)
            window.setBackgroundDrawable(ColorDrawable(Color.WHITE))
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.addFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            )
            val attrs = window.attributes
            attrs.width = 1
            attrs.height = 1
            attrs.gravity = Gravity.TOP or Gravity.START
            attrs.x = 0
            attrs.y = 0
            attrs.dimAmount = 0f
            window.attributes = attrs
            window.setLayout(1, 1)
        }
        dialog.show()
        dialog.window?.setLayout(1, 1)
    }

    fun setVerificationVisible(visible: Boolean) {
        if (closed) return
        cancelButton.visibility = if (visible) View.VISIBLE else View.GONE
        val window = dialog.window ?: return
        val attrs = window.attributes
        if (visible) {
            window.clearFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            )
            attrs.width = ViewGroup.LayoutParams.MATCH_PARENT
            attrs.height = ViewGroup.LayoutParams.MATCH_PARENT
            attrs.gravity = Gravity.CENTER
            attrs.x = 0
            attrs.y = 0
            attrs.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            window.attributes = attrs
            signer.webView.requestFocus()
        } else {
            window.addFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            )
            attrs.width = 1
            attrs.height = 1
            attrs.gravity = Gravity.TOP or Gravity.START
            attrs.x = 0
            attrs.y = 0
            attrs.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            window.attributes = attrs
        }
        window.setLayout(attrs.width, attrs.height)
        signer.webView.requestLayout()
    }

    fun close() {
        if (closed) return
        closed = true
        runCatching { dialog.dismiss() }
        signer.close()
    }
}
