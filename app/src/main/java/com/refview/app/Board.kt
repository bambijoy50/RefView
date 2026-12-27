package com.refview.app

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Board model and geometry. Plain Kotlin with no Android imports, so it can be tested on any JVM.
 * "World" is the infinite canvas; "screen" is pixels inside a BoardView.
 */

/**
 * One image on the board. x/y is its centre; rotation is in degrees.
 *
 * [crop] is the part shown, as fractions of the whole picture. w, h, x and y describe that part,
 * so everything except drawing and cropping can ignore it. The image file is never cut.
 */
data class Item(
    val id: String,
    val file: String,
    val w: Float,
    val h: Float,
    val x: Float = 0f,
    val y: Float = 0f,
    val scale: Float = 1f,
    val rotation: Float = 0f,
    val flip: Boolean = false,
    val gray: Boolean = false,
    val crop: Box = Box.FULL,
) {
    /** A world point in the item's own unrotated, unflipped units, measured from its centre. */
    fun toLocal(px: Float, py: Float): Pair<Float, Float> {
        val a = Math.toRadians(-rotation.toDouble())
        val dx = (px - x).toDouble()
        val dy = (py - y).toDouble()
        val lx = dx * cos(a) - dy * sin(a)
        val ly = dx * sin(a) + dy * cos(a)
        return Pair((if (flip) -lx else lx).toFloat() / scale, ly.toFloat() / scale)
    }

    fun contains(px: Float, py: Float): Boolean {
        val (lx, ly) = toLocal(px, py)
        return abs(lx) <= w / 2 && abs(ly) <= h / 2
    }

    /** Shows a different part of the picture, leaving what stays visible exactly where it was. */
    fun withCrop(next: Box): Item {
        val fullW = w / crop.width
        val fullH = h / crop.height
        val dx = (next.cx - crop.cx) * fullW * scale * (if (flip) -1 else 1)
        val dy = (next.cy - crop.cy) * fullH * scale
        val a = Math.toRadians(rotation.toDouble())
        return copy(
            w = fullW * next.width,
            h = fullH * next.height,
            x = x + (dx * cos(a) - dy * sin(a)).toFloat(),
            y = y + (dx * sin(a) + dy * cos(a)).toFloat(),
            crop = next,
        )
    }

    fun bounds(): Box {
        val a = Math.toRadians(rotation.toDouble())
        val c = abs(cos(a)).toFloat()
        val s = abs(sin(a)).toFloat()
        val hw = (w * c + h * s) * scale / 2
        val hh = (w * s + h * c) * scale / 2
        return Box(x - hw, y - hh, x + hw, y + hh)
    }
}

data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val cx get() = (left + right) / 2
    val cy get() = (top + bottom) / 2
    fun union(o: Box) = Box(min(left, o.left), min(top, o.top), max(right, o.right), max(bottom, o.bottom))

    companion object {
        val FULL = Box(0f, 0f, 1f, 1f)
    }
}

/** Which sides of a crop box a finger is holding. All four means the whole box is moving. */
data class CropGrab(val left: Boolean, val top: Boolean, val right: Boolean, val bottom: Boolean) {

    /** The box after dragging by (dx, dy), in fractions of the picture, from where it [start]ed. */
    fun drag(start: Box, dx: Float, dy: Float): Box {
        if (left && top && right && bottom) {
            val mx = dx.coerceIn(-start.left, 1f - start.right)
            val my = dy.coerceIn(-start.top, 1f - start.bottom)
            return Box(start.left + mx, start.top + my, start.right + mx, start.bottom + my)
        }
        return Box(
            if (left) (start.left + dx).coerceIn(0f, max(0f, start.right - MIN)) else start.left,
            if (top) (start.top + dy).coerceIn(0f, max(0f, start.bottom - MIN)) else start.top,
            if (right) (start.right + dx).coerceIn(min(1f, start.left + MIN), 1f) else start.right,
            if (bottom) (start.bottom + dy).coerceIn(min(1f, start.top + MIN), 1f) else start.bottom,
        )
    }

    companion object {
        private const val MIN = 0.04f

        /** What a touch at (x, y) takes hold of, or null if it is clear of the box. */
        fun at(box: Box, x: Float, y: Float, tolX: Float, tolY: Float): CropGrab? {
            if (x < box.left - tolX || x > box.right + tolX) return null
            if (y < box.top - tolY || y > box.bottom + tolY) return null
            // Reach inwards less on a small box, so its middle can still be held.
            val inX = min(tolX, box.width / 3)
            val inY = min(tolY, box.height / 3)
            val grab = CropGrab(
                x < box.left + inX, y < box.top + inY, x > box.right - inX, y > box.bottom - inY
            )
            return if (grab.left || grab.top || grab.right || grab.bottom) grab
                   else CropGrab(true, true, true, true)
        }
    }
}

/** cx/cy is the world point shown at the centre of the view. */
data class Camera(val cx: Float = 0f, val cy: Float = 0f, val zoom: Float = 1f) {
    fun worldX(sx: Float, viewW: Int) = (sx - viewW / 2f) / zoom + cx
    fun worldY(sy: Float, viewH: Int) = (sy - viewH / 2f) / zoom + cy

    fun panBy(dx: Float, dy: Float) = copy(cx = cx - dx / zoom, cy = cy - dy / zoom)

    /** Zooms while keeping the world point under (sx, sy) where it is. */
    fun zoomAbout(factor: Float, sx: Float, sy: Float, viewW: Int, viewH: Int): Camera {
        val z = (zoom * factor).coerceIn(MIN_ZOOM, MAX_ZOOM)
        val wx = worldX(sx, viewW)
        val wy = worldY(sy, viewH)
        return Camera(wx - (sx - viewW / 2f) / z, wy - (sy - viewH / 2f) / z, z)
    }

    companion object {
        const val MIN_ZOOM = 0.01f
        const val MAX_ZOOM = 40f

        fun fit(box: Box, viewW: Int, viewH: Int, pad: Float): Camera {
            val w = max(1f, viewW - 2 * pad)
            val h = max(1f, viewH - 2 * pad)
            val z = min(w / max(1f, box.width), h / max(1f, box.height))
            return Camera(box.cx, box.cy, z.coerceIn(MIN_ZOOM, MAX_ZOOM))
        }
    }
}

object Layout {
    private const val ROW = 400f
    private const val GAP = 12f

    fun boundsOf(items: List<Item>): Box? =
        items.map { it.bounds() }.reduceOrNull { a, b -> a.union(b) }

    /** Packs items into rows of equal width, in list order. [aspect] is the wanted width / height. */
    fun pack(items: List<Item>, aspect: Float, centerX: Float = 0f, top: Float = 0f): List<Item> {
        if (items.isEmpty()) return items
        fun rowW(i: Item) = ROW * i.w / i.h
        val total = items.sumOf { rowW(it).toDouble() }.toFloat()
        val target = max(sqrt(total * ROW * aspect), items.maxOf { rowW(it) })

        val rows = mutableListOf(mutableListOf<Item>())
        var used = 0f
        for (item in items) {
            val w = rowW(item)
            // Break where the row ends up closest to the target width.
            if (used > 0 && used + w / 2 > target) {
                rows.add(mutableListOf())
                used = 0f
            }
            rows.last().add(item)
            used += w
        }

        val out = ArrayList<Item>(items.size)
        var y = top
        rows.forEachIndexed { index, row ->
            val gaps = GAP * (row.size - 1)
            var h = ROW * (target - gaps) / row.sumOf { rowW(it).toDouble() }.toFloat()
            // A short last row would otherwise blow up to full width.
            if (index == rows.lastIndex) h = min(h, ROW * 1.25f)
            val width = row.sumOf { (h * it.w / it.h).toDouble() }.toFloat() + gaps
            var x = centerX - width / 2
            for (item in row) {
                val w = h * item.w / item.h
                out += item.copy(x = x + w / 2, y = y + h / 2, scale = h / item.h, rotation = 0f)
                x += w + GAP
            }
            y += h + GAP
        }
        return out
    }
}

/** A two-finger move/scale/rotate of one item, always computed from where the pinch started. */
class ItemPinch(
    private val base: Item,
    private val focusX: Float,
    private val focusY: Float,
    private val span: Float,
    private val angle: Float,
) {
    fun apply(fx: Float, fy: Float, newSpan: Float, newAngle: Float): Item {
        val scale = (base.scale * newSpan / max(1f, span)).coerceIn(0.02f, 100f)
        val rotation = snap(base.rotation + wrap(newAngle - angle))
        val k = scale / base.scale
        val a = Math.toRadians((rotation - base.rotation).toDouble())
        val dx = (base.x - focusX) * k
        val dy = (base.y - focusY) * k
        return base.copy(
            x = fx + (dx * cos(a) - dy * sin(a)).toFloat(),
            y = fy + (dx * sin(a) + dy * cos(a)).toFloat(),
            scale = scale,
            rotation = wrap(rotation),
        )
    }

    companion object {
        /** Sticks to right angles so images are easy to keep straight. */
        fun snap(deg: Float): Float {
            val near = (deg / 90f).roundToInt() * 90f
            return if (abs(deg - near) < 6f) near else deg
        }

        /** Normalises to -180..180. */
        fun wrap(deg: Float): Float {
            var d = deg % 360f
            if (d > 180f) d -= 360f
            if (d < -180f) d += 360f
            return d
        }

        fun distance(x1: Float, y1: Float, x2: Float, y2: Float) = hypot(x2 - x1, y2 - y1)
    }
}
