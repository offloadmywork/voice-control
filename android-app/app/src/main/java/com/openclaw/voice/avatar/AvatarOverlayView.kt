package com.openclaw.voice.avatar

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.airbnb.lottie.LottieAnimationView
import com.openclaw.voice.R

class AvatarOverlayView(context: Context) : FrameLayout(context) {
    private val dragRing: View
    private val core: LottieAnimationView
    private val openButton: TextView
    private val reloadButton: TextView
    private val updateButton: TextView
    private val versionLabel: TextView

    init {
        setPadding(dp(4), dp(4), dp(4), dp(4))
        clipChildren = false

        dragRing = View(context).apply {
            background = null
        }
        addView(
            dragRing,
            LayoutParams(dp(132), dp(132), Gravity.CENTER)
        )

        core = LottieAnimationView(context).apply {
            repeatCount = com.airbnb.lottie.LottieDrawable.INFINITE
            setMinAndMaxProgress(0f, 1f)
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
        }
        addView(
            core,
            LayoutParams(dp(88), dp(88), Gravity.CENTER)
        )

        openButton = TextView(context).apply {
            text = "Open"
            gravity = Gravity.CENTER
            textSize = 11f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#455A64"))
                setStroke(dp(2), Color.WHITE)
            }
            alpha = 0.95f
        }
        addView(
            openButton,
            LayoutParams(dp(56), dp(56), Gravity.END or Gravity.BOTTOM)
        )

        reloadButton = TextView(context).apply {
            text = "↻"
            gravity = Gravity.CENTER
            textSize = 16f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#2196F3"))
                setStroke(dp(1), Color.WHITE)
            }
            alpha = 0.95f
        }
        addView(
            reloadButton,
            LayoutParams(dp(40), dp(40), Gravity.START or Gravity.BOTTOM)
        )

        updateButton = TextView(context).apply {
            text = "⬆"
            gravity = Gravity.CENTER
            textSize = 14f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#4CAF50"))
                setStroke(dp(1), Color.WHITE)
            }
            alpha = 0.95f
        }
        addView(
            updateButton,
            LayoutParams(dp(40), dp(40), Gravity.START or Gravity.TOP)
        )

        versionLabel = TextView(context).apply {
            text = "v${context.packageManager.getPackageInfo(context.packageName, 0).versionName}"
            textSize = 8f
            setTextColor(Color.parseColor("#80FFFFFF"))
            gravity = Gravity.CENTER
        }
        addView(
            versionLabel,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.TOP)
        )
    }

    fun coreView(): LottieAnimationView = core

    fun dragHandle(): View = dragRing

    fun openControl(): View = openButton

    fun reloadControl(): View = reloadButton

    fun updateControl(): View = updateButton

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }
}
