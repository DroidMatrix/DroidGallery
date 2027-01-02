package org.droidmatrix.droidgallery

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.text.Editable
import android.text.InputFilter
import android.text.TextUtils
import android.text.TextWatcher
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

class BoardPickerView(
    context: Context,
    private val source: Uri,
    private val store: BoardsStore,
    private val onClose: () -> Unit,
    private val onChoose: (Uri, String) -> Unit
) : LinearLayout(context) {
    private val ink = 0xff171615.toInt()
    private val muted = 0xff625b56.toInt()
    private val cream = 0xfffaf7f3.toInt()
    private val field = 0xffeee8e2.toInt()
    private val io = Executors.newSingleThreadExecutor()
    private val thumbnails = Executors.newFixedThreadPool(2)
    private var closed = false
    private var creating = false
    private var saving = false
    private var boards = emptyList<BoardsStore.Board>()
    private var filtered = emptyList<BoardsStore.Board>()
    private var loaded = false
    private var loadFailed = false
    private val title = label("Move to board", 22f, true)
    private val preview = photoView()
    private val search = input("Search boards")
    private val name = input("Board name").apply { filters = arrayOf(InputFilter.LengthFilter(80)) }
    private val listAdapter = BoardAdapter()
    private val grid = RecyclerView(context).apply {
        layoutManager = LinearLayoutManager(context)
        adapter = listAdapter
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
    }
    private val message = label("", 15f).apply {
        gravity = Gravity.CENTER
        setTextColor(muted)
    }
    private val action = label("+ Create board", 16f, true).apply {
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = ripple(ink, 24)
        isFocusable = true
        setOnClickListener { if (creating) save() else openCreate() }
    }

    init {
        orientation = VERTICAL
        isClickable = true
        isFocusableInTouchMode = true
        setBackgroundColor(cream)
        setPadding(dp(16), dp(8), dp(16), dp(12))

        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val back = ImageView(context).apply {
            setImageResource(R.drawable.ic_arrow_left)
            setColorFilter(ink)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            contentDescription = "Back"
            background = ripple(Color.TRANSPARENT, 24)
            isFocusable = true
            setOnClickListener { back() }
        }
        header.addView(back, LayoutParams(dp(48), dp(48)).apply { marginStart = -dp(8) })
        header.addView(title, LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        header.addView(preview, LayoutParams(dp(48), dp(48)))
        addView(header, LayoutParams(-1, dp(56)))
        thumbnail(source, preview)

        val searchIcon = context.getDrawable(R.drawable.ic_search)?.mutate()?.apply {
            setTint(muted)
            setBounds(0, 0, dp(20), dp(20))
        }
        search.setCompoundDrawablesRelative(searchIcon, null, null, null)
        search.compoundDrawablePadding = dp(8)
        search.imeOptions = EditorInfo.IME_ACTION_SEARCH
        search.setOnEditorActionListener { _, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_SEARCH) false
            else { hideKeyboard(); true }
        }
        name.imeOptions = EditorInfo.IME_ACTION_DONE
        name.setOnEditorActionListener { _, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_DONE) false else { save(); true }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = filter()
            override fun afterTextChanged(text: Editable?) = Unit
        })
        addView(search, fieldParams())
        addView(name, fieldParams())
        addView(grid, LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })
        addView(message, LayoutParams(-1, 0, 1f))
        addView(action, LayoutParams(-1, dp(48)).apply { topMargin = dp(10) })
        render()
        reload()
    }

    fun back() {
        if (saving) return
        hideKeyboard()
        if (!creating) {
            onClose()
        } else {
            creating = false
            name.text.clear()
            requestFocus()
            render()
        }
    }

    fun close() {
        closed = true
        hideKeyboard()
        io.shutdown()
        thumbnails.shutdownNow()
    }

    private fun reload() {
        io.execute {
            val result = runCatching { store.boards() }
            post {
                if (closed) return@post
                loadFailed = result.isFailure
                boards = result.getOrDefault(emptyList())
                loaded = true
                filter()
            }
        }
    }

    private fun filter() {
        val query = search.text.toString().trim()
        filtered = boards.filter { it.name.contains(query, ignoreCase = true) }
        listAdapter.notifyDataSetChanged()
        render()
    }

    private fun render() {
        title.text = if (creating) "Create board" else "Move to board"
        search.visibility = if (creating) GONE else VISIBLE
        name.visibility = if (creating) VISIBLE else GONE
        grid.visibility = if (!creating && filtered.isNotEmpty()) VISIBLE else GONE
        message.visibility = if (grid.visibility == VISIBLE) GONE else VISIBLE
        message.text = when {
            creating -> ""
            !loaded -> "Loading boards…"
            loadFailed -> "Could not load boards."
            boards.isEmpty() -> "No boards yet"
            else -> "No matching boards"
        }
        action.text = if (creating) "Create and move" else "+ Create board"
    }

    private fun openCreate() {
        creating = true
        render()
        name.requestFocus()
        name.post { if (creating && !closed) keyboard().showSoftInput(name, InputMethodManager.SHOW_IMPLICIT) }
    }

    private fun save() {
        if (saving) return
        val value = name.text.toString().trim()
        if (value.isEmpty()) { name.error = "Enter a board name"; return }
        saving = true
        action.isEnabled = false
        name.isEnabled = false
        io.execute {
            val result = runCatching { store.create(value) }
            post {
                if (closed) return@post
                saving = false
                action.isEnabled = true
                name.isEnabled = true
                result.onSuccess { uri ->
                    hideKeyboard()
                    name.text.clear()
                    creating = false
                    requestFocus()
                    render()
                    reload()
                    onChoose(uri, value)
                }.onFailure { error ->
                    name.error = if (error is IllegalArgumentException) error.message else "Could not create this board"
                }
            }
        }
    }

    private fun dp(n: Int) = (resources.displayMetrics.density * n + 0.5f).toInt()
    private fun fieldParams() = LayoutParams(-1, dp(50)).apply { topMargin = dp(12) }
    private fun keyboard() = context.getSystemService(InputMethodManager::class.java)
    private fun hideKeyboard() { keyboard().hideSoftInputFromWindow(windowToken, 0) }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun ripple(color: Int, radius: Int) = RippleDrawable(
        ColorStateList.valueOf(0x1f5c5148), rounded(color, radius), rounded(Color.WHITE, radius)
    )

    private fun label(value: String, size: Float, bold: Boolean = false) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(ink)
        if (bold) setTypeface(null, Typeface.BOLD)
    }

    private fun input(hintText: String) = EditText(context).apply {
        hint = hintText
        textSize = 16f
        setSingleLine()
        setTextColor(ink)
        setHintTextColor(muted)
        background = rounded(field, 16)
        setPadding(dp(14), 0, dp(14), 0)
    }

    private fun photoView() = ImageView(context).apply {
        background = rounded(field, 12)
        clipToOutline = true
        scaleType = ImageView.ScaleType.CENTER_CROP
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun thumbnail(uri: Uri, target: ImageView) {
        target.tag = uri
        thumbnails.execute {
            val bitmap = runCatching { if (context.contentResolver.getType(uri)?.startsWith("video/") == true) {
                    videoThumbnail(context, uri, Size(144, 144))
                } else context.contentResolver.loadThumbnail(uri, Size(144, 144), null) }.getOrNull()
            target.post { if (!closed && target.tag == uri) target.setImageBitmap(bitmap) }
        }
    }

    private inner class Holder(val row: LinearLayout, val cover: ImageView, val name: TextView) : RecyclerView.ViewHolder(row)

    private inner class BoardAdapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = filtered.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val row = LinearLayout(context).apply {
                layoutParams = RecyclerView.LayoutParams(-1, dp(72))
                gravity = Gravity.CENTER_VERTICAL
                background = ripple(Color.TRANSPARENT, 16)
                isFocusable = true
                setPadding(0, 0, dp(8), 0)
            }
            val cover = photoView()
            val name = label("", 17f, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
            row.addView(cover, LayoutParams(dp(54), dp(54)))
            row.addView(name, LayoutParams(0, -2, 1f).apply { marginStart = dp(14) })
            row.addView(label("›", 25f))
            return Holder(row, cover, name)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val board = filtered[position]
            holder.name.text = board.name
            holder.row.contentDescription = board.name
            holder.cover.tag = null
            holder.cover.setImageBitmap(null)
            board.covers.firstOrNull()?.let { thumbnail(it, holder.cover) }
            holder.row.setOnClickListener {
                hideKeyboard()
                requestFocus()
                onChoose(board.id, board.name)
            }
        }

        override fun onViewRecycled(holder: Holder) {
            holder.cover.tag = null
            holder.cover.setImageBitmap(null)
        }
    }
}
