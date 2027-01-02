package org.droidmatrix.droidgallery

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.text.Editable
import android.text.TextWatcher
import android.util.Size
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

class BoardsView(context: Context, private val store: BoardsStore, private val decode: (Uri) -> Bitmap?, private val connectFolder: (String?) -> Unit, private val openMedia: (Uri, Boolean) -> Unit) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(n: Int) = (n * density + 0.5f).toInt()
    private val worker = Executors.newFixedThreadPool(2)
    private var generation = 0
    private var boardId: Uri? = null
    private val header = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val search = EditText(context).apply { hint = "Search boards"; textSize = 15f; setSingleLine(); setPadding(dp(16), 0, dp(12), 0); background = rounded(0xfff0edeb.toInt(), 24) }
    private val create = TextView(context).apply { text = "+"; textSize = 27f; gravity = Gravity.CENTER; contentDescription = "Create board"; background = rounded(0xfff0edeb.toInt(), 24); setOnClickListener { promptCreate() } }
    private val scroll = ScrollView(context).apply { clipToPadding = false; setPadding(0, 0, 0, dp(90)) }
    private val grid = LinearLayout(context).apply { orientation = VERTICAL }
    init {
        orientation = VERTICAL; setPadding(dp(16), dp(12), dp(16), 0)
        header.addView(search, LayoutParams(0, dp(48), 1f)); header.addView(create, LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) })
        addView(header); scroll.addView(grid); addView(scroll, LayoutParams(-1, 0, 1f))
        search.addTextChangedListener(object : TextWatcher { override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {} ; override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { if (boardId == null) render() }; override fun afterTextChanged(s: Editable?) {} })
        render()
    }
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    fun refresh() { render() }
    fun isInsideBoard() = boardId != null
    fun goBack() { boardId = null; render() }
    fun adjacent(uri: Uri, direction: Int): Uri? {
        val list = runCatching { boardId?.let(store::members) }.getOrNull()
            ?.filterNot { it.video }?.map { it.uri } ?: return null
        val index = list.indexOf(uri)
        return if (index >= 0) list.getOrNull(index + direction) else null
    }
    fun promptCreate(draft: String = "") {
        val input = EditText(context).apply {
            hint = "Board name"; setSingleLine(); textSize = 16f
            setText(draft); setSelection(text.length)
            setPadding(dp(16), 0, dp(16), 0)
            filters = arrayOf(android.text.InputFilter.LengthFilter(80))
            background = rounded(0xfff0edeb.toInt(), 14)
        }
        val content = LinearLayout(context).apply {
            orientation = VERTICAL; setPadding(dp(24), dp(24), dp(24), dp(16))
            background = rounded(0xfffffaf7.toInt(), 28)
        }
        val title = TextView(context).apply { text = "Create board"; textSize = 21f; gravity = Gravity.CENTER; setTextColor(Color.BLACK); setTypeface(null, Typeface.BOLD) }
        val submit = TextView(context).apply { text = "Create board"; textSize = 16f; gravity = Gravity.CENTER; setTextColor(Color.WHITE); background = rounded(Color.BLACK, 25) }
        val cancel = TextView(context).apply { text = "Cancel"; textSize = 15f; gravity = Gravity.CENTER; setTextColor(Color.DKGRAY) }
        content.addView(title, LayoutParams(-1, dp(32)))
        content.addView(input, LayoutParams(-1, dp(52)).apply { topMargin = dp(18) })
        content.addView(submit, LayoutParams(-1, dp(50)).apply { topMargin = dp(18) })
        content.addView(cancel, LayoutParams(-1, dp(48)))
        val dialog = AlertDialog.Builder(context).setView(content).create()
        submit.setOnClickListener {
            val name = input.text.toString().trim()
            if (name.isEmpty()) { input.error = "Enter a name"; return@setOnClickListener }
            try {
                store.validateName(name)
                if (!store.hasAccess()) {
                    connectFolder(name)
                    dialog.dismiss()
                } else {
                    createBoard(name)
                    dialog.dismiss()
                }
            }
            catch (error: IllegalArgumentException) { input.error = error.message }
            catch (_: Exception) { input.error = "Could not write to the boards folder" }
        }
        cancel.setOnClickListener { dialog.dismiss() }
        dialog.setOnDismissListener { create.animate().rotation(0f).setDuration(220).start() }
        create.animate().rotation(-45f).setDuration(220).start()
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(resources.displayMetrics.widthPixels - dp(64), -2)
    }
    fun createBoard(name: String) {
        store.create(name)
        boardId = null
        if (search.text.isNotEmpty()) search.text.clear() else render()
    }

    private fun boardMenu(board: BoardsStore.Board) {
        FancyDialog.show(context, board.name, actions = listOf(
            "Rename" to { d -> d.dismiss(); renameBoard(board) },
            "Delete" to { d -> d.dismiss(); FancyDialog.show(context, "Delete board?", "You can delete an empty board folder.", actions = listOf(
                "Delete board" to { confirm ->
                    confirm.dismiss()
                    try { store.delete(board.id); render() }
                    catch (error: Exception) { Toast.makeText(context, error.message ?: "Could not delete board", Toast.LENGTH_LONG).show() }
                },
                "Cancel" to { confirm -> confirm.dismiss() }
            )) },
            "Cancel" to { d -> d.dismiss() }
        ))
    }
    private fun renameBoard(board: BoardsStore.Board) {
        val input = EditText(context).apply { setSingleLine(); filters = arrayOf(android.text.InputFilter.LengthFilter(80)); setText(board.name); setSelection(text.length) }
        FancyDialog.show(context, "Rename board", input = input, actions = listOf(
            "Save" to { dialog ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) input.error = "Enter a name"
                else try { store.rename(board.id, name); dialog.dismiss(); render() } catch (error: IllegalArgumentException) { input.error = error.message }
            catch (_: Exception) { input.error = "Could not write to the boards folder" }
            },
            "Cancel" to { dialog -> dialog.dismiss() }
        ))
    }
    private fun cover(uri: Uri, image: ImageView, token: Int) {
        worker.execute {
            val thumbnail = if (Build.VERSION.SDK_INT >= 29) runCatching {
                context.contentResolver.loadThumbnail(uri, Size(360, 360), null)
            }.getOrNull() else null
            val bitmap = thumbnail ?: runCatching { decode(uri) }.getOrNull()
            image.post { if (token == generation && bitmap != null) image.setImageBitmap(bitmap) }
        }
    }
    fun render() {
        try { renderFolders() }
        catch (_: Exception) {
            boardId = null
            grid.removeAllViews()
            search.visibility = View.VISIBLE
            create.text = "+"
            create.contentDescription = "Connect boards folder"
            create.setOnClickListener { connectFolder(null) }
            grid.addView(TextView(context).apply { text = "Could not read boards. Tap + to reconnect DCIM."; setPadding(0, dp(24), 0, 0) })
        }
    }
    private fun renderFolders() {
        generation++; val token = generation; grid.removeAllViews()
        if (boardId == null) {
            search.visibility = View.VISIBLE; create.text = "+"; create.contentDescription = "Create board"; create.setOnClickListener { promptCreate() }
            val boards = store.boards(search.text.toString().trim())
            if (boards.isEmpty()) { grid.addView(TextView(context).apply { text = if (search.text.isEmpty()) "No boards yet. Tap + to create one." else "No matching boards."; setTextColor(Color.DKGRAY); setPadding(0, dp(24), 0, 0) }); return }
            boards.chunked(2).forEach { pair ->
                val line = LinearLayout(context).apply { orientation = HORIZONTAL }
                pair.forEachIndexed { index, board ->
                    val item = LinearLayout(context).apply { orientation = VERTICAL; setOnClickListener { boardId = board.id; render() } }
                    val coverLayout = LinearLayout(context).apply { orientation = HORIZONTAL; background = rounded(0xffe8e8e8.toInt(), 16); clipToOutline = true }
                    if (board.covers.isNotEmpty()) {
                        val main = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }; coverLayout.addView(main, LayoutParams(0, -1, 1.4f)); cover(board.covers[0], main, token)
                        if (board.covers.size > 1) { val stack = LinearLayout(context).apply { orientation = VERTICAL }; coverLayout.addView(stack, LayoutParams(0, -1, 1f).apply { marginStart = dp(2) }); board.covers.drop(1).forEach { uri -> val img = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }; stack.addView(img, LayoutParams(-1, 0, 1f).apply { bottomMargin = dp(1) }); cover(uri, img, token) } }
                    }
                    item.addView(coverLayout, LayoutParams(-1, dp(150)))
                    val row = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                    row.addView(TextView(context).apply { text = board.name; textSize = 16f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setTypeface(null, Typeface.BOLD); setPadding(dp(2), dp(6), 0, 0) }, LayoutParams(0, -2, 1f))
                    val menu = TextView(context).apply { text = "⋯"; textSize = 26f; gravity = Gravity.CENTER; contentDescription = "Options for ${board.name}" }
                    menu.setOnClickListener { boardMenu(board) }
                    row.addView(menu, LayoutParams(dp(48), dp(48)))
                    item.addView(row); item.addView(TextView(context).apply { text = if (board.count == 1) "1 item" else "${board.count} items"; textSize = 13f; setTextColor(Color.DKGRAY) })
                    line.addView(item, LayoutParams(0, -2, 1f).apply { if (index == 0) marginEnd = dp(6) else marginStart = dp(6) })
                }
                if (pair.size == 1) line.addView(View(context), LayoutParams(0, 1, 1f).apply { marginStart = dp(6) })
                grid.addView(line, LayoutParams(-1, -2).apply { topMargin = dp(16) })
            }
        } else {
            search.visibility = View.GONE; create.text = "‹"; create.contentDescription = "Back to boards"; create.setOnClickListener { goBack() }
            val id = boardId ?: return
            val title = store.boards().firstOrNull { it.id == id }?.name ?: "Board"
            grid.addView(TextView(context).apply { text = title; textSize = 20f; setTypeface(null, Typeface.BOLD); setPadding(0, dp(16), 0, dp(8)) })
            val media = store.members(id)
            if (media.isEmpty()) grid.addView(TextView(context).apply {
                text = "No items yet. Hold a photo or video on Home to move it here."
                setTextColor(Color.DKGRAY)
            })
            media.chunked(2).forEach { pair ->
                val line = LinearLayout(context).apply { orientation = HORIZONTAL }
                pair.forEachIndexed { index, item ->
                    val tile = FrameLayout(context).apply {
                        background = rounded(0xffe8e8e8.toInt(), 16)
                        clipToOutline = true
                        contentDescription = if (item.video) "Play video" else "Open photo"
                        setOnClickListener { openMedia(item.uri, item.video) }
                    }
                    val image = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
                    tile.addView(image, FrameLayout.LayoutParams(-1, -1))
                    if (item.video) {
                        tile.addView(TextView(context).apply {
                            text = "▶"
                            gravity = Gravity.CENTER
                            setTextColor(Color.WHITE)
                            setShadowLayer(3f, 0f, 1f, Color.BLACK)
                        }, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.BOTTOM or Gravity.END))
                    }
                    line.addView(tile, LayoutParams(0, dp(150), 1f).apply {
                        if (index == 0) marginEnd = dp(6) else marginStart = dp(6)
                    })
                    cover(item.uri, image, token)
                }
                if (pair.size == 1) line.addView(View(context), LayoutParams(0, 1, 1f).apply { marginStart = dp(6) })
                grid.addView(line, LayoutParams(-1, -2).apply { topMargin = dp(12) })
            }

        }
    }
    fun close() { generation++; worker.shutdownNow() }
}
