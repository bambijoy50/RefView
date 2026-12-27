package com.refview.app

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import android.util.Log
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The one board, shared by the editor and the floating window.
 * Everything here is called on the main thread; disk and decoding work runs on [io].
 */
object Store {
    private const val TAG = "RefView"
    private const val MAX_UNDO = 50
    private val LEVELS = intArrayOf(512, 1024, 2048, 4096)

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var app: Context
    private lateinit var imageDir: File
    private lateinit var boardFile: AtomicFile
    private lateinit var cache: LruCache<String, Bitmap>
    private val pending = HashSet<String>()
    private val failed = HashSet<String>()
    private val undoStack = ArrayDeque<List<Item>>()
    private val listeners = LinkedHashSet<() -> Unit>()

    /** Bottom to top. Items are immutable, so an old list is a complete undo step. */
    var items: List<Item> = emptyList()
        private set

    val canUndo get() = undoStack.isNotEmpty()

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        imageDir = File(app.filesDir, "images").apply { mkdirs() }
        boardFile = AtomicFile(File(app.filesDir, "board.json"))

        val memory = ActivityManager.MemoryInfo()
        app.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        val cacheKb = (memory.totalMem / 1024 / 12).coerceIn(96L * 1024, 384L * 1024).toInt()
        cache = object : LruCache<String, Bitmap>(cacheKb) {
            override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount / 1024
        }
        load()
    }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun changed() = listeners.toList().forEach { it() }

    // ---- Editing ----

    /** Shows a change while a gesture is in progress. Follow with [commit]. */
    fun preview(next: List<Item>) {
        items = next
        changed()
    }

    /** Records an undo step back to [before] and saves. */
    fun commit(before: List<Item>) {
        if (before == items) return
        undoStack.addLast(before)
        if (undoStack.size > MAX_UNDO) undoStack.removeFirst()
        save()
        changed()
    }

    fun edit(next: List<Item>) {
        val before = items
        items = next
        commit(before)
    }

    fun update(id: String, change: (Item) -> Item) =
        edit(items.map { if (it.id == id) change(it) else it })

    fun undo() {
        items = undoStack.removeLastOrNull() ?: return
        save()
        changed()
    }

    // ---- Importing ----

    /** Copies images into the app, so the board survives the originals being moved or deleted. */
    fun importImages(uris: List<Uri>, aspect: Float, done: (added: Int, failed: Int) -> Unit) {
        io.execute {
            val added = uris.mapNotNull { importOne(it) }
            main.post {
                if (added.isNotEmpty()) {
                    val old = Layout.boundsOf(items)
                    val placed =
                        if (old == null) Layout.pack(added, aspect)
                        else Layout.pack(added, aspect, old.cx, old.bottom + 40f)
                    edit(items + placed)
                }
                done(added.size, uris.size - added.size)
            }
        }
    }

    private fun importOne(uri: Uri): Item? {
        val id = UUID.randomUUID().toString()
        val file = File(imageDir, id)
        return try {
            val input = app.contentResolver.openInputStream(uri) ?: return null
            input.use { source -> file.outputStream().use { source.copyTo(it) } }
            // Decoding proves it is a readable image and gives its size after EXIF rotation.
            val bitmap = decode(file, 1024)
            cache.put(key(id, 1024), bitmap)
            Item(id, id, bitmap.width.toFloat(), bitmap.height.toFloat())
        } catch (e: Exception) {
            Log.w(TAG, "Could not import image", e)
            file.delete()
            null
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "Image too large to import", e)
            file.delete()
            null
        }
    }

    // ---- Bitmaps ----

    private fun key(file: String, level: Int) = "$file@$level"

    private fun decode(file: File, maxSide: Int): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            val longest = max(info.size.width, info.size.height)
            if (longest > maxSide) {
                val k = maxSide.toFloat() / longest
                decoder.setTargetSize(
                    max(1, (info.size.width * k).roundToInt()),
                    max(1, (info.size.height * k).roundToInt()),
                )
            }
        }

    /**
     * Best bitmap available now for an image drawn [pixels] long on screen. If a better size
     * exists it is decoded in the background and listeners are told when it is ready.
     */
    fun bitmap(item: Item, pixels: Float, maxLevel: Int): Bitmap? {
        val level = (LEVELS.firstOrNull { it >= pixels } ?: LEVELS.last()).coerceAtMost(maxLevel)
        val wanted = key(item.file, level)
        cache.get(wanted)?.let { return it }

        if (wanted !in failed && pending.add(wanted)) {
            io.execute {
                val bitmap = try {
                    decode(File(imageDir, item.file), level)
                } catch (e: Exception) {
                    Log.w(TAG, "Could not decode image", e)
                    null
                } catch (e: OutOfMemoryError) {
                    Log.w(TAG, "Out of memory decoding at $level", e)
                    null
                }
                main.post {
                    pending.remove(wanted)
                    if (bitmap != null) cache.put(wanted, bitmap) else failed.add(wanted)
                    changed()
                }
            }
        }
        return LEVELS.reversed().firstNotNullOfOrNull { cache.get(key(item.file, it)) }
    }

    // ---- Saving ----

    private fun save() {
        val snapshot = items
        io.execute {
            val array = JSONArray()
            for (i in snapshot) {
                array.put(
                    JSONObject()
                        .put("id", i.id).put("file", i.file)
                        .put("w", i.w.toDouble()).put("h", i.h.toDouble())
                        .put("x", i.x.toDouble()).put("y", i.y.toDouble())
                        .put("scale", i.scale.toDouble()).put("rotation", i.rotation.toDouble())
                        .put("flip", i.flip).put("gray", i.gray)
                        .put("cropL", i.crop.left.toDouble()).put("cropT", i.crop.top.toDouble())
                        .put("cropR", i.crop.right.toDouble()).put("cropB", i.crop.bottom.toDouble())
                )
            }
            val json = JSONObject().put("version", 1).put("items", array).toString()
            try {
                val out = boardFile.startWrite()
                try {
                    out.write(json.toByteArray())
                    boardFile.finishWrite(out)
                } catch (e: Exception) {
                    boardFile.failWrite(out)
                    throw e
                }
            } catch (e: Exception) {
                Log.e(TAG, "Could not save board", e)
            }
        }
    }

    private fun load() {
        if (!boardFile.baseFile.exists()) return
        try {
            val array = JSONObject(String(boardFile.readFully())).getJSONArray("items")
            items = (0 until array.length()).map { n ->
                val o = array.getJSONObject(n)
                Item(
                    id = o.getString("id"),
                    file = o.getString("file"),
                    w = o.getDouble("w").toFloat(),
                    h = o.getDouble("h").toFloat(),
                    x = o.getDouble("x").toFloat(),
                    y = o.getDouble("y").toFloat(),
                    scale = o.getDouble("scale").toFloat(),
                    rotation = o.getDouble("rotation").toFloat(),
                    flip = o.getBoolean("flip"),
                    gray = o.getBoolean("gray"),
                    // Missing from boards saved before cropping existed.
                    crop = Box(
                        o.optDouble("cropL", 0.0).toFloat(), o.optDouble("cropT", 0.0).toFloat(),
                        o.optDouble("cropR", 1.0).toFloat(), o.optDouble("cropB", 1.0).toFloat(),
                    ),
                )
            }
        } catch (e: Exception) {
            // Leave the image files alone: the board may still be recoverable.
            Log.e(TAG, "Could not read board", e)
            return
        }
        // Undo history does not outlive the app, so files of deleted images can go now.
        val used = items.mapTo(HashSet()) { it.file }
        io.execute {
            imageDir.listFiles()?.forEach { if (it.name !in used) it.delete() }
        }
    }
}
