package com.refview.app

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max

/**
 * Draws the board and handles touch.
 *
 * Always: drag to pan, pinch to zoom, double-tap an image to focus it (again to see everything).
 * When [editable]: tap selects, dragging the selected image moves it, pinching on it resizes and
 * rotates it, and a long press picks up any image directly.
 */
@SuppressLint("ViewConstructor")
class BoardView(context: Context, private val editable: Boolean) : View(context) {

    var onSelectionChanged: () -> Unit = {}

    private var topInset = 0
    private var bottomInset = 0

    /** Space kept clear when fitting, for the status bar and toolbar. */
    fun setInsets(top: Int, bottom: Int) {
        topInset = top
        bottomInset = bottom
        refit()
    }

    var selectedId: String? = null
        private set
    val selected: Item? get() = selectedId?.let { id -> Store.items.find { it.id == id } }

    private enum class Mode { NONE, PAN, MOVE_ITEM, PINCH_VIEW, PINCH_ITEM }

    /** What the camera is framing, so it can be framed again when the view is resized. */
    private sealed interface Frame {
        object All : Frame
        data class One(val id: String) : Frame
        object Free : Frame
    }

    private var camera = Camera()
    private var frame: Frame = Frame.All
    private var animator: ValueAnimator? = null

    private var mode = Mode.NONE
    private var moved = false
    private var before: List<Item> = emptyList()
    private var lastX = 0f
    private var lastY = 0f
    private var lastSpan = 1f
    private var itemPinch: ItemPinch? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    private val density = resources.displayMetrics.density
    private val rect = RectF()
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val grayFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
    private val emptyPaint = Paint().apply { color = Ui.SURFACE }
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Ui.ACCENT
    }

    private val storeListener: () -> Unit = {
        if (selectedId != null && selected == null) select(null)
        if (mode == Mode.NONE) refit()
        invalidate()
    }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (editable) select(itemAt(e.x, e.y)?.id)
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val hit = itemAt(e.x, e.y)
            if (hit == null || frame == Frame.One(hit.id)) showAll() else show(Frame.One(hit.id))
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (!editable) return
            val hit = itemAt(e.x, e.y) ?: return
            select(hit.id)
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            lastX = e.x
            lastY = e.y
            mode = Mode.MOVE_ITEM
            moved = true
        }
    })

    // ---- Camera ----

    fun showAll() = show(Frame.All)

    fun select(id: String?) {
        if (id == selectedId) return
        selectedId = id
        onSelectionChanged()
        invalidate()
    }

    private fun framed(): Camera? {
        val box = when (val f = frame) {
            Frame.All -> Layout.boundsOf(Store.items)
            is Frame.One -> Store.items.find { it.id == f.id }?.bounds()
            Frame.Free -> null
        } ?: return null
        val usable = height - topInset - bottomInset
        if (width <= 0 || usable <= 0) return null
        val cam = Camera.fit(box, width, usable, 8 * density)
        return cam.copy(cy = cam.cy + (bottomInset - topInset) / 2f / cam.zoom)
    }

    private fun show(target: Frame) {
        frame = target
        val to = framed() ?: return
        val from = camera
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                camera = Camera(
                    from.cx + (to.cx - from.cx) * t,
                    from.cy + (to.cy - from.cy) * t,
                    from.zoom + (to.zoom - from.zoom) * t,
                )
                invalidate()
            }
            start()
        }
    }

    private fun refit() {
        if (animator?.isRunning == true) return
        framed()?.let { camera = it }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        animator?.cancel()
        refit()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        Store.addListener(storeListener)
        storeListener()
    }

    override fun onDetachedFromWindow() {
        Store.removeListener(storeListener)
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    // ---- Drawing ----

    override fun onDraw(canvas: Canvas) {
        val left = camera.worldX(0f, width)
        val right = camera.worldX(width.toFloat(), width)
        val top = camera.worldY(0f, height)
        val bottom = camera.worldY(height.toFloat(), height)
        val visible = Store.items.filter {
            val b = it.bounds()
            b.right >= left && b.left <= right && b.bottom >= top && b.top <= bottom
        }
        // Full detail only when looking closely, which keeps memory in check on big boards.
        val maxLevel = if (visible.size <= 2) 4096 else 2048

        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(camera.zoom, camera.zoom)
        canvas.translate(-camera.cx, -camera.cy)
        for (item in visible) {
            canvas.save()
            canvas.translate(item.x, item.y)
            canvas.rotate(item.rotation)
            canvas.scale(if (item.flip) -item.scale else item.scale, item.scale)
            rect.set(-item.w / 2, -item.h / 2, item.w / 2, item.h / 2)
            val pixels = max(item.w, item.h) * item.scale * camera.zoom
            val bitmap = Store.bitmap(item, pixels, maxLevel)
            if (bitmap == null) {
                canvas.drawRect(rect, emptyPaint)
            } else {
                imagePaint.colorFilter = if (item.gray) grayFilter else null
                canvas.drawBitmap(bitmap, null, rect, imagePaint)
            }
            if (item.id == selectedId) {
                outlinePaint.strokeWidth = 2 * density / (item.scale * camera.zoom)
                canvas.drawRect(rect, outlinePaint)
            }
            canvas.restore()
        }
        canvas.restore()
    }

    // ---- Touch ----

    private fun itemAt(sx: Float, sy: Float): Item? {
        val x = camera.worldX(sx, width)
        val y = camera.worldY(sy, height)
        return Store.items.lastOrNull { it.contains(x, y) }
    }

    private fun onSelected(sx: Float, sy: Float): Boolean =
        editable && selected?.contains(camera.worldX(sx, width), camera.worldY(sy, height)) == true

    private fun replace(item: Item) =
        Store.preview(Store.items.map { if (it.id == item.id) item else it })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animator?.cancel()
                before = Store.items
                moved = false
                lastX = e.x
                lastY = e.y
                mode = if (onSelected(e.x, e.y)) Mode.MOVE_ITEM else Mode.PAN
            }

            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2) startPinch(e, 0, 1)

            MotionEvent.ACTION_MOVE ->
                if (mode == Mode.PINCH_VIEW || mode == Mode.PINCH_ITEM) pinch(e) else drag(e)

            MotionEvent.ACTION_POINTER_UP -> {
                val left = (0 until e.pointerCount).filter { it != e.actionIndex }
                if (left.size >= 2) {
                    startPinch(e, left[0], left[1])
                } else {
                    lastX = e.getX(left[0])
                    lastY = e.getY(left[0])
                    mode = if (mode == Mode.PINCH_ITEM) Mode.MOVE_ITEM else Mode.PAN
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                mode = Mode.NONE
                itemPinch = null
                Store.commit(before)
            }
        }
        // After our own state is set, because a long press or double tap may change it.
        gestures.onTouchEvent(e)
        return true
    }

    private fun drag(e: MotionEvent) {
        val dx = e.x - lastX
        val dy = e.y - lastY
        if (!moved && hypot(dx, dy) < slop) return
        moved = true
        lastX = e.x
        lastY = e.y
        when (mode) {
            Mode.PAN -> {
                frame = Frame.Free
                camera = camera.panBy(dx, dy)
                invalidate()
            }
            Mode.MOVE_ITEM -> selected?.let {
                frame = Frame.Free
                replace(it.copy(x = it.x + dx / camera.zoom, y = it.y + dy / camera.zoom))
            }
            else -> Unit
        }
    }

    private fun startPinch(e: MotionEvent, a: Int, b: Int) {
        val fx = (e.getX(a) + e.getX(b)) / 2
        val fy = (e.getY(a) + e.getY(b)) / 2
        moved = true
        frame = Frame.Free
        lastX = fx
        lastY = fy
        lastSpan = span(e, a, b)
        val item = selected
        // A pinch keeps acting on whatever it started on.
        val onItem = if (mode == Mode.PINCH_ITEM || mode == Mode.PINCH_VIEW) mode == Mode.PINCH_ITEM
                     else onSelected(fx, fy)
        if (onItem && item != null) {
            mode = Mode.PINCH_ITEM
            itemPinch = ItemPinch(
                item, camera.worldX(fx, width), camera.worldY(fy, height), lastSpan, angle(e, a, b)
            )
        } else {
            mode = Mode.PINCH_VIEW
        }
    }

    private fun pinch(e: MotionEvent) {
        if (e.pointerCount < 2) return
        val fx = (e.getX(0) + e.getX(1)) / 2
        val fy = (e.getY(0) + e.getY(1)) / 2
        val span = span(e, 0, 1)
        if (mode == Mode.PINCH_ITEM) {
            itemPinch?.let {
                replace(it.apply(camera.worldX(fx, width), camera.worldY(fy, height), span, angle(e, 0, 1)))
            }
        } else {
            camera = camera.panBy(fx - lastX, fy - lastY)
                .zoomAbout(span / lastSpan, fx, fy, width, height)
            lastX = fx
            lastY = fy
            lastSpan = span
            invalidate()
        }
    }

    private fun span(e: MotionEvent, a: Int, b: Int) =
        max(1f, ItemPinch.distance(e.getX(a), e.getY(a), e.getX(b), e.getY(b)))

    private fun angle(e: MotionEvent, a: Int, b: Int) =
        Math.toDegrees(atan2(e.getY(b) - e.getY(a), e.getX(b) - e.getX(a)).toDouble()).toFloat()
}
