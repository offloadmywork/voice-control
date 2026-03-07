package com.openclaw.voice.avatar

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.TextView
import com.airbnb.lottie.RenderMode
import com.openclaw.voice.AppUpdater
import kotlinx.coroutines.*
import kotlin.math.abs

class AvatarController(
    private val context: Context,
    private val onPttStart: () -> Unit,
    private val onPttEnd: () -> Unit,
    private val onOpenApp: () -> Unit
) {
    data class Config(
        val driftIntervalMs: Long = 1200L,
        val redockDelayMs: Long = 4200L,
        val dockMarginPx: Int = 24,
        val driftAmplitudePx: Int = 12,
        val moveAnimMs: Long = 320L,
        val flairCooldownMs: Long = 9000L,
        val devBaseUrl: String = "http://10.0.0.4:8011/tools/avatar_pipeline_out/staging_assets"
    )

    private val config = Config()
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var overlayView: AvatarOverlayView? = null
    private var windowManager: WindowManager? = null
    private var params: WindowManager.LayoutParams? = null
    private var currentState = AvatarState.IDLE
    private var motionState = AvatarMotionState.IDLE_DOCKED
    private var lastManualMoveAt = 0L
    private var dockX = 48
    private var dockY = 220
    private var driftPhase = 0
    private var lastFlairAt = 0L

    private val isPowerSaveMode: Boolean
        get() {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            return pm.isPowerSaveMode
        }

    fun bind(
        container: AvatarOverlayView,
        windowManager: WindowManager,
        layoutParams: WindowManager.LayoutParams
    ) {
        this.overlayView = container
        this.windowManager = windowManager
        this.params = layoutParams

        container.openControl().setOnClickListener { onOpenApp() }
        container.reloadControl().setOnClickListener { reloadAnimation() }
        container.updateControl().setOnClickListener { downloadAndInstallUpdate() }
        container.coreView().setOnTouchListener(coreTouchListener)
        container.dragHandle().setOnTouchListener(dragTouchListener)

        applyStateVisuals(AvatarState.IDLE)
        startAutoMotion()
    }

    fun setState(state: AvatarState, reason: String? = null) {
        if (state == AvatarState.FLAIR && isPowerSaveMode) {
            return
        }
        currentState = state
        motionState = when (state) {
            AvatarState.LISTENING -> AvatarMotionState.PRESSING
            else -> motionState
        }
        applyStateVisuals(state)

        if (state == AvatarState.ERROR || state == AvatarState.FLAIR) {
            handler.postDelayed({
                if (currentState == state) {
                    setState(AvatarState.IDLE, "recover")
                }
            }, 1200L)
        }

        if (state == AvatarState.IDLE) {
            maybeTriggerFlair()
        }
    }

    fun startAutoMotion() {
        handler.removeCallbacks(driftRunnable)
        handler.removeCallbacks(redockRunnable)
        handler.postDelayed(driftRunnable, config.driftIntervalMs)
    }

    fun stopAutoMotion() {
        handler.removeCallbacks(driftRunnable)
        handler.removeCallbacks(redockRunnable)
        scope.cancel()
    }

    fun moveTo(x: Int, y: Int, animated: Boolean) {
        val p = params ?: return
        val view = overlayView ?: return
        val wm = windowManager ?: return

        if (!animated) {
            p.x = x
            p.y = y
            wm.updateViewLayout(view, p)
            return
        }

        val startX = p.x
        val startY = p.y
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = config.moveAnimMs
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                val t = anim.animatedFraction
                p.x = (startX + ((x - startX) * t)).toInt()
                p.y = (startY + ((y - startY) * t)).toInt()
                wm.updateViewLayout(view, p)
            }
            start()
        }
    }

    private fun maybeTriggerFlair() {
        val now = System.currentTimeMillis()
        if (now - lastFlairAt < config.flairCooldownMs) return
        if (isPowerSaveMode) return
        lastFlairAt = now
        setState(AvatarState.FLAIR, "idle_flair")
    }

    private fun reloadAnimation() {
        applyStateVisuals(currentState)
    }

    private fun downloadAndInstallUpdate() {
        val btn = overlayView?.updateControl() as? TextView ?: return
        AppUpdater.download(
            context = context,
            scope = scope,
            onStart = { btn.isEnabled = false; btn.text = "…" },
            onDone = { btn.isEnabled = true; btn.text = "⬆" },
            onError = { btn.isEnabled = true; btn.text = "⬆" }
        )
    }

    private fun applyStateVisuals(state: AvatarState) {
        val view = overlayView ?: return
        val core = view.coreView()
        core.repeatCount = when (state) {
            AvatarState.ERROR, AvatarState.FLAIR -> 0
            else -> com.airbnb.lottie.LottieDrawable.INFINITE
        }

        val asset = when (state) {
            AvatarState.IDLE -> "avatar_idle_loop.json"
            AvatarState.LISTENING -> "avatar_listening_loop.json"
            AvatarState.PROCESSING -> "avatar_processing_loop.json"
            AvatarState.SPEAKING -> "avatar_speaking_loop.json"
            AvatarState.ERROR -> "avatar_error_once.json"
            AvatarState.FLAIR -> "avatar_flair_once.json"
        }

        core.setRenderMode(if (isPowerSaveMode) RenderMode.SOFTWARE else RenderMode.AUTOMATIC)

        val url = "${config.devBaseUrl}/$asset?t=${System.currentTimeMillis()}"
        core.setAnimationFromUrl(url)
        core.playAnimation()

        if (state == AvatarState.ERROR || state == AvatarState.FLAIR) {
            core.removeAllAnimatorListeners()
            core.addAnimatorListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    core.removeAllAnimatorListeners()
                    if (currentState == state) {
                        setState(AvatarState.IDLE, "oneshot_done")
                    }
                }
            })
        } else {
            core.removeAllAnimatorListeners()
        }
    }

    private val driftRunnable = object : Runnable {
        override fun run() {
            if (currentState == AvatarState.IDLE && motionState != AvatarMotionState.PRESSING) {
                motionState = AvatarMotionState.IDLE_DRIFT
                val amplitude = if (isPowerSaveMode) config.driftAmplitudePx / 2 else config.driftAmplitudePx
                val offsetX = if (driftPhase % 2 == 0) amplitude else -amplitude
                val offsetY = if (driftPhase % 3 == 0) amplitude / 2 else -(amplitude / 2)
                moveTo(dockX + offsetX, dockY + offsetY, animated = true)
                driftPhase++
                handler.postDelayed(redockRunnable, 450L)
            }
            handler.postDelayed(this, config.driftIntervalMs)
        }
    }

    private val redockRunnable = Runnable {
        if (currentState != AvatarState.LISTENING) {
            motionState = AvatarMotionState.IDLE_DOCKED
            moveTo(dockX, dockY, animated = true)
        }
    }

    private val coreTouchListener = object : View.OnTouchListener {
        override fun onTouch(v: View?, event: MotionEvent?): Boolean {
            event ?: return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    motionState = AvatarMotionState.PRESSING
                    setState(AvatarState.LISTENING, "ptt_down")
                    onPttStart()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    setState(AvatarState.PROCESSING, "ptt_up")
                    onPttEnd()
                    return true
                }
            }
            return false
        }
    }

    private val dragTouchListener = object : View.OnTouchListener {
        private var startX = 0
        private var startY = 0
        private var downX = 0f
        private var downY = 0f

        override fun onTouch(v: View?, event: MotionEvent?): Boolean {
            event ?: return false
            val p = params ?: return false
            val view = overlayView ?: return false
            val wm = windowManager ?: return false

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = p.x
                    startY = p.y
                    downX = event.rawX
                    downY = event.rawY
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (abs(dx) > 4 || abs(dy) > 4) {
                        p.x = startX + dx
                        p.y = startY + dy
                        wm.updateViewLayout(view, p)
                        lastManualMoveAt = System.currentTimeMillis()
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    settleDockPosition()
                    return true
                }
            }
            return false
        }
    }

    private fun settleDockPosition() {
        val p = params ?: return
        val display = context.resources.displayMetrics
        val leftX = config.dockMarginPx
        val rightX = display.widthPixels - (overlayView?.width ?: 180) - config.dockMarginPx
        dockX = if (p.x < display.widthPixels / 2) leftX else rightX
        dockY = p.y.coerceIn(config.dockMarginPx, display.heightPixels - 220)

        handler.removeCallbacks(redockRunnable)
        handler.postDelayed(redockRunnable, config.redockDelayMs)
    }
}
