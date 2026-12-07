package com.cocauto.helper.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.cocauto.helper.model.BotRunStatus
import com.cocauto.helper.model.BotStateStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.hypot

/**
 * Full-screen OLED battery-saving Black Screen overlay ("🌙 Treo màn hình đen") that keeps
 * Clash of Clans awake and actively running underneath while minimizing OLED power draw and
 * blocking accidental pocket touches:
 *
 * - Keeps the outer window VISIBLE at `screenBrightness = 0.01f` + `FLAG_KEEP_SCREEN_ON` so
 *   Android never locks/freezes the game and never flashes bright during frame capture.
 * - During `screencap`, temporarily hides ONLY the inner `#000000` content view for ~1 frame
 *   so OCR/vision receives a 100% unobstructed full-color Clash of Clans bitmap!
 * - During bot ADB touch/swipe/pinch injection, temporarily applies `FLAG_NOT_TOUCHABLE` so
 *   every bot action passes straight through to Clash of Clans without unlocking black screen.
 * - Deliberate human double-tap anywhere (within 380ms) cleanly exits Black Screen mode.
 * - Optional ultra-dim status text gently shifts position every 20s to prevent OLED burn-in.
 */
class BlackScreenOverlayManager(
    private val context: Context,
    private val windowManager: WindowManager,
    private val overlayWindowType: Int = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
    private val onDismissedByUser: () -> Unit = {},
) {
    private var rootFrame: FrameLayout? = null
    private var blackContent: FrameLayout? = null
    private var statusBox: LinearLayout? = null
    private var titleText: TextView? = null
    private var detailText: TextView? = null
    private var questText: TextView? = null
    private var hintText: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var uiScope: CoroutineScope? = null
    private var collectJob: Job? = null
    private var driftJob: Job? = null

    private var lastTapMs: Long = 0L
    private var lastTapX: Float = 0f
    private var lastTapY: Float = 0f
    private var tempHintHideRunnable: Runnable? = null

    val isShowing: Boolean get() = rootFrame != null

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (rootFrame != null) return

        val dp = { value: Int ->
            TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                value.toFloat(),
                context.resources.displayMetrics,
            ).toInt()
        }
        val maxDoubleTapDistPx = dp(95).toFloat()

        val root = FrameLayout(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
        }

        val content = FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        blackContent = content

        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(14), dp(20), dp(14))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            )
        }
        statusBox = box

        val title = TextView(context).apply {
            text = "🌙 CoC Auto — Đang treo màn hình đen"
            setTextColor(Color.parseColor("#586778"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
        }
        titleText = title

        val detail = TextView(context).apply {
            text = "Đang chạy tự động..."
            setTextColor(Color.parseColor("#424E5C"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
        }
        detailText = detail

        val quest = TextView(context).apply {
            visibility = View.GONE
            setTextColor(Color.parseColor("#3E5E4B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        }
        questText = quest

        val hint = TextView(context).apply {
            text = "Chạm đúp 2 lần nhanh để mở lại màn hình"
            setTextColor(Color.parseColor("#36414D"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
        }
        hintText = hint

        box.addView(title)
        box.addView(detail)
        box.addView(quest)
        box.addView(hint)
        content.addView(box)
        root.addView(content)

        // Absorb stray pocket touches; deliberate human double-tap unlocks Black Screen cleanly
        root.setOnTouchListener { _, event ->
            if (botPassThroughActive) return@setOnTouchListener false
            if (event.action == MotionEvent.ACTION_DOWN) {
                val now = System.currentTimeMillis()
                val dist = hypot((event.rawX - lastTapX).toDouble(), (event.rawY - lastTapY).toDouble()).toFloat()
                if (now - lastTapMs in 45L..400L && dist <= maxDoubleTapDistPx) {
                    lastTapMs = 0L
                    hide(fromUserDoubleTap = true)
                } else {
                    lastTapMs = now
                    lastTapX = event.rawX
                    lastTapY = event.rawY
                    // If user chose pure-black mode (no dim clock), briefly reveal the unlock hint on single tap
                    if (!BotStateStore.config.value.safety.blackScreenShowDimClock) {
                        flashUnlockHintBriefly()
                    }
                }
            }
            true
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            screenBrightness = 0.01f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        runCatching {
            windowManager.addView(root, params)
            rootFrame = root
            layoutParams = params
            activeInstance = this
            applyClockVisibility()
            BotStateStore.updateRuntime { it.copy(blackScreenActive = true) }
            startObservingStateAndDrift(dp)
        }
    }

    fun hide(fromUserDoubleTap: Boolean = false) {
        tempHintHideRunnable?.let { mainHandler.removeCallbacks(it) }
        tempHintHideRunnable = null
        collectJob?.cancel()
        collectJob = null
        driftJob?.cancel()
        driftJob = null
        uiScope?.cancel()
        uiScope = null

        rootFrame?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        if (activeInstance === this) {
            activeInstance = null
            botPassThroughActive = false
        }
        rootFrame = null
        blackContent = null
        statusBox = null
        titleText = null
        detailText = null
        questText = null
        hintText = null
        layoutParams = null
        BotStateStore.updateRuntime { it.copy(blackScreenActive = false) }
        if (fromUserDoubleTap) {
            onDismissedByUser()
        }
    }

    private fun applyClockVisibility() {
        val showClock = BotStateStore.config.value.safety.blackScreenShowDimClock
        statusBox?.visibility = if (showClock) View.VISIBLE else View.INVISIBLE
    }

    private fun flashUnlockHintBriefly() {
        val box = statusBox ?: return
        box.visibility = View.VISIBLE
        tempHintHideRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            if (!BotStateStore.config.value.safety.blackScreenShowDimClock) {
                statusBox?.visibility = View.INVISIBLE
            }
        }
        tempHintHideRunnable = r
        mainHandler.postDelayed(r, 2_200L)
    }

    private fun startObservingStateAndDrift(dp: (Int) -> Int) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        uiScope = scope

        collectJob = scope.launch {
            BotStateStore.runtime.collectLatest { snap ->
                val isRunning = snap.status == BotRunStatus.RUNNING || snap.status == BotRunStatus.WAITING_GAME
                titleText?.text = when {
                    isRunning -> "🌙 CoC Auto — Đang treo màn hình đen"
                    snap.status == BotRunStatus.PAUSED -> "🌙 CoC Auto — Đang tạm dừng"
                    else -> "🌙 CoC Auto — Đã dừng"
                }
                val s = snap.stats
                val statusLine = if (!isRunning && snap.lastStopReason.isNotBlank()) {
                    snap.lastStopReason
                } else {
                    snap.currentAction
                }
                detailText?.text = "$statusLine\nTrận: ${s.attacksCompleted} • BB: ${s.builderBaseAttacks} • Nâng: ${s.buildingsUpgraded}/${s.wallsUpgraded}T • Gem: +${s.gemsEarned}"

                val q = snap.activeQuestTarget
                if (q != null) {
                    questText?.visibility = View.VISIBLE
                    questText?.text = "Mục tiêu Gem: ${q.title} (${q.currentProgress}/${q.targetProgress} • ${q.progressPercent}%)"
                } else {
                    questText?.visibility = View.GONE
                }
                applyClockVisibility()
            }
        }

        // Gentle burn-in protection: shift dim text position every 20 seconds on OLED panels
        val driftOffsetsDp = listOf(
            0 to 0,
            -36 to -28,
            38 to -24,
            -32 to 32,
            34 to 28,
            0 to -42,
        )
        driftJob = scope.launch {
            var idx = 0
            while (isActive) {
                delay(20_000L)
                idx = (idx + 1) % driftOffsetsDp.size
                val (dxDp, dyDp) = driftOffsetsDp[idx]
                statusBox?.translationX = dp(dxDp).toFloat()
                statusBox?.translationY = dp(dyDp).toFloat()
            }
        }
    }

    private fun applyPassThroughOnMain(passThrough: Boolean) {
        val root = rootFrame ?: return
        val params = layoutParams ?: return
        val newFlags = if (passThrough) {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        if (params.flags != newFlags) {
            params.flags = newFlags
            runCatching { windowManager.updateViewLayout(root, params) }
        }
    }

    private fun applyHiddenForCaptureOnMain(hidden: Boolean) {
        // Keep the outer window VISIBLE at 1% brightness (zero backlight flash!),
        // hiding ONLY the inner black content view so `screencap` sees full Clash of Clans!
        blackContent?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        rootFrame?.invalidate()
    }

    companion object {
        @Volatile
        private var activeInstance: BlackScreenOverlayManager? = null

        @Volatile
        private var botPassThroughActive: Boolean = false

        private val mainHandler = Handler(Looper.getMainLooper())

        val isActive: Boolean
            get() = activeInstance?.isShowing == true

        /**
         * Temporarily makes the Black Screen overlay click-through (`FLAG_NOT_TOUCHABLE`) so
         * ADB touch/swipe/pinch events land cleanly on Clash of Clans underneath while the OLED
         * panel stays 100% black.
         */
        fun setPassThroughSync(passThrough: Boolean) {
            botPassThroughActive = passThrough
            val inst = activeInstance ?: return
            if (Looper.myLooper() == Looper.getMainLooper()) {
                inst.applyPassThroughOnMain(passThrough)
                return
            }
            val latch = CountDownLatch(1)
            mainHandler.post {
                try {
                    inst.applyPassThroughOnMain(passThrough)
                } finally {
                    latch.countDown()
                }
            }
            runCatching { latch.await(80L, TimeUnit.MILLISECONDS) }
        }

        /**
         * Temporarily hides ONLY the inner black content layer for the duration of `screencap`,
         * awaiting 1 display frame via [Choreographer] when hiding so SurfaceFlinger finishes
         * compositing the transparent frame before capture begins.
         */
        fun setHiddenForCaptureSync(hidden: Boolean) {
            val inst = activeInstance ?: return
            if (Looper.myLooper() == Looper.getMainLooper()) {
                inst.applyHiddenForCaptureOnMain(hidden)
                return
            }
            val latch = CountDownLatch(1)
            mainHandler.post {
                inst.applyHiddenForCaptureOnMain(hidden)
                if (hidden) {
                    runCatching {
                        Choreographer.getInstance().postFrameCallback {
                            latch.countDown()
                        }
                    }.onFailure { latch.countDown() }
                } else {
                    latch.countDown()
                }
            }
            runCatching { latch.await(if (hidden) 95L else 60L, TimeUnit.MILLISECONDS) }
        }
    }
}
