package com.refview.app

import android.annotation.TargetApi
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher

/** The full-screen editor. */
class MainActivity : Activity() {

    private lateinit var board: BoardView
    private lateinit var empty: TextView
    private lateinit var boardBar: LinearLayout
    private lateinit var imageBar: LinearLayout
    private lateinit var cropBar: LinearLayout
    private lateinit var undoButton: TextView
    private var floatWhenAllowed = false
    private var backCallback: OnBackInvokedCallback? = null

    private val storeListener: () -> Unit = { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        setContentView(buildUi())
        Store.addListener(storeListener)
        refresh()
        if (savedInstanceState == null) importShared(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        importShared(intent)
    }

    override fun onResume() {
        super.onResume()
        // Back from the "Display over other apps" settings page.
        if (floatWhenAllowed) {
            floatWhenAllowed = false
            if (Settings.canDrawOverlays(this)) startFloating()
        }
    }

    override fun onDestroy() {
        Store.removeListener(storeListener)
        super.onDestroy()
    }

    // ---- Interface ----

    private fun buildUi(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Ui.BOARD) }

        board = BoardView(this, editable = true).apply { onSelectionChanged = { refresh() } }
        root.addView(board, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        empty = TextView(this).apply {
            text = getString(R.string.empty_board)
            setTextColor(Ui.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            setPadding(dp(40), 0, dp(40), 0)
        }
        root.addView(empty, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))

        undoButton = button(R.string.undo) { Store.undo() }
        boardBar = bar(
            button(R.string.add, Ui.ACCENT) { pickImages() },
            button(R.string.arrange) { arrange() },
            button(R.string.fit) { board.showAll() },
            undoButton,
            button(R.string.clear) { clear() },
            button(R.string.float_it, Ui.ACCENT) { float() },
        )
        imageBar = bar(
            button(R.string.flip) { change { it.copy(flip = !it.flip) } },
            button(R.string.crop) { board.startCrop() },
            button(R.string.gray) { change { it.copy(gray = !it.gray) } },
            button(R.string.straighten) { change { it.copy(rotation = 0f) } },
            button(R.string.front) { bringToFront() },
            button(R.string.delete, Ui.DANGER) { delete() },
        )
        cropBar = bar(
            button(R.string.cancel) { board.endCrop(apply = false) },
            button(R.string.whole_image) { board.resetCrop() },
            button(R.string.done, Ui.ACCENT) { board.endCrop(apply = true) },
        )
        val bars = FrameLayout(this).apply {
            background = Ui.rounded(Ui.SURFACE, dp(16).toFloat())
            isClickable = true // Touches between buttons must not reach the board.
            addView(boardBar)
            addView(imageBar)
            addView(cropBar)
        }
        val barHeight = dp(52)
        val margin = dp(10)
        val barParams = FrameLayout.LayoutParams(MATCH_PARENT, barHeight, Gravity.BOTTOM)
        root.addView(bars, barParams)

        fun place(left: Int, top: Int, right: Int, bottom: Int) {
            barParams.setMargins(margin + left, 0, margin + right, margin + bottom)
            bars.layoutParams = barParams
            board.setInsets(top, barHeight + 2 * margin + bottom)
        }
        place(0, 0, 0, 0)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { _, insets ->
                val i = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                place(i.left, i.top, i.right, i.bottom)
                insets
            }
        }
        return root
    }

    private fun dp(value: Int) = Ui.dp(this, value)

    private fun button(label: Int, color: Int = Ui.TEXT, action: () -> Unit) = TextView(this).apply {
        text = getString(label)
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        gravity = Gravity.CENTER
        maxLines = 1
        isFocusable = true
        val ripple = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)
        setBackgroundResource(ripple.resourceId)
        setOnClickListener { action() }
    }

    private fun bar(vararg buttons: View) = LinearLayout(this).apply {
        layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        setPadding(dp(4), 0, dp(4), 0)
        // Width follows the label, and what is left over is shared out equally.
        for (b in buttons) addView(b, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT, 1f))
    }

    private fun refresh() {
        val current = when {
            board.isCropping -> cropBar
            board.selected != null -> imageBar
            else -> boardBar
        }
        for (b in listOf(boardBar, imageBar, cropBar)) {
            b.visibility = if (b === current) View.VISIBLE else View.GONE
        }
        if (Build.VERSION.SDK_INT >= 33) catchBack(board.isCropping)
        empty.visibility = if (Store.items.isEmpty()) View.VISIBLE else View.GONE
        undoButton.isEnabled = Store.canUndo
        undoButton.alpha = if (Store.canUndo) 1f else 0.4f
    }

    /** While cropping, Back cancels the crop instead of leaving the app. */
    @TargetApi(33)
    private fun catchBack(wanted: Boolean) {
        val current = backCallback
        if (wanted && current == null) {
            val callback = OnBackInvokedCallback { board.endCrop(apply = false) }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback
            )
            backCallback = callback
        } else if (!wanted && current != null) {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(current)
            backCallback = null
        }
    }

    /** Only called before Android 13. */
    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (board.isCropping) board.endCrop(apply = false) else super.onBackPressed()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    // ---- Board actions ----

    private fun aspect() =
        if (board.width > 0 && board.height > 0) board.width.toFloat() / board.height
        else resources.displayMetrics.run { widthPixels.toFloat() / heightPixels }

    private fun arrange() {
        Store.edit(Layout.pack(Store.items, aspect()))
        board.showAll()
    }

    private fun clear() {
        if (Store.items.isEmpty()) return
        Store.edit(emptyList())
        toast(getString(R.string.cleared))
    }

    private fun change(edit: (Item) -> Item) {
        board.selectedId?.let { Store.update(it, edit) }
    }

    private fun bringToFront() {
        val item = board.selected ?: return
        Store.edit(Store.items - item + item)
    }

    private fun delete() {
        val item = board.selected ?: return
        Store.edit(Store.items - item)
    }

    // ---- Adding images ----

    @Suppress("DEPRECATION") // The replacement needs AndroidX, which this app does without.
    private fun pickImages() {
        val intent = Intent(Intent.ACTION_GET_CONTENT)
            .setType("image/*")
            .addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        try {
            startActivityForResult(intent, PICK)
        } catch (e: ActivityNotFoundException) {
            toast(getString(R.string.no_picker))
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != PICK || resultCode != RESULT_OK || data == null) return
        val clip = data.clipData
        val uris = if (clip != null) (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
                   else listOfNotNull(data.data)
        addImages(uris)
    }

    @Suppress("DEPRECATION")
    private fun importShared(intent: Intent?) {
        // Reopening from Recents replays the old intent, which would add the images twice.
        if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE ->
                intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            else -> return
        }
        addImages(uris)
    }

    private fun addImages(all: List<Uri>) {
        // Another app must not be able to point us at our own private files.
        val uris = all.filter { it.scheme == "content" }
        if (uris.isEmpty()) return
        Store.importImages(uris, aspect()) { added, failed ->
            if (isDestroyed) return@importImages
            if (added > 0) {
                board.select(null)
                board.showAll()
            }
            if (failed > 0) toast(resources.getQuantityString(R.plurals.import_failed, failed, failed))
        }
    }

    // ---- Floating window ----

    private fun float() {
        if (Store.items.isEmpty()) {
            toast(getString(R.string.add_first))
        } else if (Settings.canDrawOverlays(this)) {
            startFloating()
        } else {
            floatWhenAllowed = true
            toast(getString(R.string.allow_overlay))
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        }
    }

    private fun startFloating() {
        startForegroundService(Intent(this, FloatingService::class.java))
        moveTaskToBack(true)
    }

    private companion object {
        const val PICK = 1
    }
}
