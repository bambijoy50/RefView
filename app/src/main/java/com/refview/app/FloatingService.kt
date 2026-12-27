package com.refview.app

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.Icon
import android.hardware.input.InputManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Shows the board in a window above other apps.
 *
 * A foreground service so Android keeps it alive while another app is in use. The window can be
 * locked (touches go to the app underneath) or shrunk to a bubble; both leave a small button
 * behind to come back with.
 */
class FloatingService : Service() {

    private lateinit var windows: WindowManager
    private lateinit var prefs: SharedPreferences
    private lateinit var panel: FrameLayout
    private lateinit var header: LinearLayout
    private lateinit var grip: ImageView
    private lateinit var title: TextView
    private lateinit var board: BoardView
    private lateinit var grayButton: ImageView
    private lateinit var params: WindowManager.LayoutParams
    private var bubble: View? = null
    private var opacity = 1f
    private var locked = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        goForeground()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        Store.init(this)
        windows = getSystemService(WindowManager::class.java)
        prefs = getSharedPreferences("window", MODE_PRIVATE)
        buildPanel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CLOSE) stopSelf()
        else if (::panel.isInitialized) restore()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        removeBubble()
        if (::panel.isInitialized) windows.removeView(panel)
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::panel.isInitialized) return
        resizeTo(params.width, params.height)
        moveTo(params.x, params.y)
        bubble?.let {
            val p = it.layoutParams as WindowManager.LayoutParams
            placeBubble(it, p, p.x, p.y)
        }
    }

    // ---- Panel ----

    private fun dp(value: Int) = Ui.dp(this, value)
    private val screenW get() = resources.displayMetrics.widthPixels
    private val screenH get() = resources.displayMetrics.heightPixels

    @SuppressLint("ClickableViewAccessibility")
    private fun buildPanel() {
        opacity = prefs.getFloat("opacity", 1f)

        title = TextView(this).apply {
            setTextColor(Ui.MUTED)
            textSize = 12f
            maxLines = 1
            setPadding(dp(10), 0, 0, 0)
            gravity = Gravity.CENTER_VERTICAL
        }
        // The board has its own background so that it can fade while the bar stays solid.
        board = BoardView(this, editable = false).apply {
            setBackgroundColor(Ui.BOARD)
            alpha = opacity
        }
        grayButton = icon(R.drawable.ic_gray, R.string.gray_view) { setGray(!board.grayAll) }
        header = LinearLayout(this).apply {
            setBackgroundColor(Ui.SURFACE)
            addView(title, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            addView(grayButton)
            addView(icon(R.drawable.ic_opacity, R.string.opacity) { cycleOpacity() })
            addView(icon(R.drawable.ic_lock, R.string.lock) { lock() })
            addView(icon(R.drawable.ic_open, R.string.edit_board) { openEditor() })
            addView(icon(R.drawable.ic_minimize, R.string.minimize) { minimize() })
            addView(icon(R.drawable.ic_close, R.string.close) { stopSelf() })
            setOnTouchListener(Drag({ params.x to params.y }, ::moveTo, ::savePlace))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(header, LinearLayout.LayoutParams(MATCH_PARENT, dp(40)))
            addView(
                board,
                LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f),
            )
        }
        grip = ImageView(this).apply {
            setImageResource(R.drawable.ic_resize)
            contentDescription = getString(R.string.resize)
            scaleType = ImageView.ScaleType.FIT_END
            setPadding(dp(18), dp(18), dp(3), dp(3))
            setOnTouchListener(Drag({ params.width to params.height }, ::resizeTo, ::savePlace))
        }
        panel = FrameLayout(this).apply {
            background = Ui.rounded(Color.TRANSPARENT, dp(12).toFloat())
            clipToOutline = true
            addView(content, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(grip, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.BOTTOM or Gravity.END))
        }

        val (w, h) = fitSize(prefs.getInt("w", dp(280)), prefs.getInt("h", dp(300)))
        params = windowParams(w, h).apply {
            x = prefs.getInt("x", dp(16)).coerceIn(0, max(0, screenW - w))
            y = prefs.getInt("y", dp(80)).coerceIn(0, max(0, screenH - h))
        }
        showOpacity()
        setGray(prefs.getBoolean("gray", false))
        windows.addView(panel, params)
    }

    private fun windowParams(w: Int, h: Int) = WindowManager.LayoutParams(
        w, h,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        // Not focusable: the keyboard and Back button stay with the app underneath.
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.LEFT }

    private fun icon(image: Int, label: Int, action: () -> Unit) = ImageView(this).apply {
        setImageResource(image)
        contentDescription = getString(label)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(8), dp(10), dp(8), dp(10))
        layoutParams = LinearLayout.LayoutParams(dp(36), MATCH_PARENT)
        setOnClickListener { action() }
    }

    private fun fitSize(w: Int, h: Int) = Pair(
        w.coerceIn(min(dp(260), screenW), screenW),
        h.coerceIn(min(dp(140), screenH), screenH),
    )

    private fun moveTo(x: Int, y: Int) {
        params.x = x.coerceIn(0, max(0, screenW - params.width))
        params.y = y.coerceIn(0, max(0, screenH - params.height))
        windows.updateViewLayout(panel, params)
    }

    private fun resizeTo(w: Int, h: Int) {
        val (fw, fh) = fitSize(w, h)
        params.width = fw
        params.height = fh
        windows.updateViewLayout(panel, params)
    }

    private fun savePlace() {
        prefs.edit()
            .putInt("x", params.x).putInt("y", params.y)
            .putInt("w", params.width).putInt("h", params.height)
            .putFloat("opacity", opacity)
            .apply()
    }

    // ---- Header actions ----

    private fun cycleOpacity() {
        val steps = listOf(1f, 0.75f, 0.5f, 0.3f)
        opacity = steps.firstOrNull { it < opacity } ?: steps.first()
        showOpacity()
        applyState()
        savePlace()
    }

    /** The bar says how see-through the window is, so it is clear why and how to get back. */
    private fun showOpacity() {
        title.text = if (opacity < 1f) "${(opacity * 100).roundToInt()}%" else getString(R.string.app_name)
    }

    private fun setGray(on: Boolean) {
        board.grayAll = on
        grayButton.background = if (on) Ui.rounded(Ui.PRESSED, dp(8).toFloat()) else null
        grayButton.isSelected = on
        prefs.edit().putBoolean("gray", on).apply()
    }

    private fun lock() {
        locked = true
        applyState()
        showBubble(
            R.drawable.ic_unlock, R.string.unlock,
            params.x + params.width - dp(BUBBLE), params.y,
        )
    }

    private fun minimize() {
        panel.visibility = View.GONE
        showBubble(R.drawable.ic_images, R.string.restore, params.x, params.y)
    }

    private fun restore() {
        removeBubble()
        locked = false
        panel.visibility = View.VISIBLE
        applyState()
    }

    private fun applyState() {
        val controls = if (locked) View.GONE else View.VISIBLE
        header.visibility = controls
        grip.visibility = controls
        val passThrough = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        params.flags =
            if (locked) params.flags or passThrough else params.flags and passThrough.inv()
        // Unlocked, only the images fade, so the buttons are always easy to see. Locked, the
        // window itself must fade: Android 12+ blocks touches through one that is too opaque.
        board.alpha = if (locked) 1f else opacity
        params.alpha = when {
            !locked -> 1f
            Build.VERSION.SDK_INT >= 31 ->
                min(opacity, getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch)
            else -> opacity
        }
        windows.updateViewLayout(panel, params)
    }

    private fun openEditor() {
        startActivity(
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        stopSelf()
    }

    // ---- Bubble ----

    @SuppressLint("ClickableViewAccessibility")
    private fun showBubble(image: Int, label: Int, x: Int, y: Int) {
        removeBubble()
        val size = dp(BUBBLE)
        val view = ImageView(this).apply {
            setImageResource(image)
            contentDescription = getString(label)
            // Bright, because it can sit on top of dark images and is the only way back.
            background = Ui.rounded(Ui.ACCENT, size / 2f)
            setColorFilter(Ui.BOARD)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener { restore() }
        }
        val p = windowParams(size, size)
        p.x = x.coerceIn(0, max(0, screenW - size))
        p.y = y.coerceIn(0, max(0, screenH - size))
        view.setOnTouchListener(Drag({ p.x to p.y }, { nx, ny -> placeBubble(view, p, nx, ny) }))
        windows.addView(view, p)
        bubble = view
    }

    private fun placeBubble(view: View, p: WindowManager.LayoutParams, x: Int, y: Int) {
        p.x = x.coerceIn(0, max(0, screenW - p.width))
        p.y = y.coerceIn(0, max(0, screenH - p.height))
        windows.updateViewLayout(view, p)
    }

    private fun removeBubble() {
        bubble?.let { windows.removeView(it) }
        bubble = null
    }

    /** Turns finger movement into changes of a pair of values; a touch that stays put is a click. */
    private inner class Drag(
        private val read: () -> Pair<Int, Int>,
        private val write: (Int, Int) -> Unit,
        private val done: () -> Unit = {},
    ) : View.OnTouchListener {
        private val slop = ViewConfiguration.get(this@FloatingService).scaledTouchSlop
        private var start = Pair(0, 0)
        private var downX = 0f
        private var downY = 0f
        private var dragging = false

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            // Raw coordinates, because the window itself moves under the finger.
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    start = read()
                    downX = e.rawX
                    downY = e.rawY
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (dragging || hypot(dx, dy) > slop) {
                        dragging = true
                        write(start.first + dx.toInt(), start.second + dy.toInt())
                    }
                }
                MotionEvent.ACTION_UP -> if (dragging) done() else v.performClick()
                MotionEvent.ACTION_CANCEL -> if (dragging) done()
            }
            return true
        }
    }

    // ---- Notification ----

    private fun goForeground() {
        val channel = NotificationChannel(
            CHANNEL, getString(R.string.channel), NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val close = PendingIntent.getService(
            this, 0,
            Intent(this, FloatingService::class.java).setAction(ACTION_CLOSE),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_images)
            .setContentTitle(getString(R.string.floating))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_close), getString(R.string.close), close
                ).build()
            )
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, notification)
        }
    }

    private companion object {
        const val BUBBLE = 48
        const val CHANNEL = "floating"
        const val ACTION_CLOSE = "com.refview.app.CLOSE"
    }
}
