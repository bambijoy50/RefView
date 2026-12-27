package com.refview.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardTest {
    private fun item(id: String, w: Float, h: Float) = Item(id, id, w, h)

    @Test fun zoomKeepsPointUnderFinger() {
        val cam = Camera(50f, -20f, 0.7f)
        val z = cam.zoomAbout(2.3f, 310f, 95f, 800, 600)
        assertEquals(cam.worldX(310f, 800), z.worldX(310f, 800), 0.01f)
        assertEquals(cam.worldY(95f, 600), z.worldY(95f, 600), 0.01f)
    }

    @Test fun hitTestFollowsRotation() {
        val tall = item("a", 200f, 20f).copy(rotation = 90f)
        assertTrue(tall.contains(0f, 90f))
        assertFalse(tall.contains(90f, 0f))
        assertEquals(200f, tall.bounds().height, 0.01f)
    }

    @Test fun packDoesNotOverlapAndKeepsAspect() {
        val items = (0 until 23).map { item("$it", 300f + it * 37 % 500, 300f + it * 91 % 700) }
        for (aspect in listOf(0.45f, 1f, 2.2f)) {
            val out = Layout.pack(items, aspect)
            assertEquals(items.map { it.id }, out.map { it.id })
            for (a in out.indices) for (b in a + 1 until out.size) {
                val p = out[a].bounds()
                val q = out[b].bounds()
                assertTrue(
                    p.right <= q.left + 0.1f || q.right <= p.left + 0.1f ||
                        p.bottom <= q.top + 0.1f || q.bottom <= p.top + 0.1f
                )
            }
            val box = Layout.boundsOf(out)!!
            assertEquals(1f, box.width / box.height / aspect, 0.4f)
        }
    }

    @Test fun packStartsAtTheGivenTop() {
        val out = Layout.pack(listOf(item("a", 100f, 50f)), 1f, centerX = 30f, top = 500f)
        assertEquals(500f, out[0].bounds().top, 0.01f)
        assertEquals(30f, out[0].x, 0.01f)
    }

    @Test fun pinchScalesAndTurnsAboutTheFingers() {
        val start = item("a", 100f, 100f).copy(x = 10f)
        val out = ItemPinch(start, 0f, 0f, 100f, 170f).apply(5f, 5f, 200f, -100f)
        assertEquals(2f, out.scale, 0.001f)
        assertEquals(90f, out.rotation, 0.001f)
        assertEquals(5f, out.x, 0.01f)
        assertEquals(25f, out.y, 0.01f)
    }

    @Test fun fitShowsWholeBox() {
        val cam = Camera.fit(Box(0f, 0f, 1000f, 100f), 500, 500, 0f)
        assertEquals(0.5f, cam.zoom, 0.001f)
        assertEquals(0f, cam.worldX(0f, 500), 0.01f)
    }
}
