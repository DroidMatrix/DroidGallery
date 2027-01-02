package org.droidmatrix.droidgallery

import android.content.ContentUris
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.RequiresApi
import java.util.concurrent.Executors
import kotlin.math.ceil

@RequiresApi(30)
class TrashView(
    context: Context,
    onBack: () -> Unit,
    private val onAction: (List<Uri>, Boolean) -> Unit
) : LinearLayout(context) {
    private data class Item(val uri: Uri, val name: String, val expires: Long, val video: Boolean, val key: String)
    private val dates = context.getSharedPreferences("trash_dates", Context.MODE_PRIVATE)
    private val worker = Executors.newSingleThreadExecutor()
    private var generation = 0
    private var photos = emptyList<Item>()
    private val selected = linkedSetOf<Uri>()
    private var selecting = false
    private val message = TextView(context).apply { gravity = Gravity.CENTER; textSize = 15f }
    private val grid: GalleryView = GalleryView(context, { uri, _ ->
        if (uri in selected) selected.remove(uri)
        else if (selected.size < 2000) selected.add(uri)
        selecting = true
        updateControls()
        gridSelectionChanged()
    }, bottomPaddingDp = 12)
    private val select = button("Select", Color.BLACK).apply {
        setOnClickListener { toggleSelection() }
    }
    private val restore = button("Restore selected", Color.WHITE, 0xff181819.toInt()).apply {
        setOnClickListener { onAction(selected.toList(), false) }
    }
    private val delete = button("Delete forever", 0xffa52019.toInt()).apply {
        setOnClickListener { onAction(selected.toList(), true) }
    }
    private val actions = LinearLayout(context).apply {
        addView(restore, LayoutParams(0, dp(48), 1f))
        addView(delete, LayoutParams(0, dp(48), 1f))
    }

    init {
        orientation = VERTICAL
        setPadding(0, dp(6), 0, dp(12))
        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_arrow_left)
            setColorFilter(Color.BLACK)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            contentDescription = "Back to Settings"
            setOnClickListener { onBack() }
        }, LayoutParams(dp(48), dp(48)))
        header.addView(TextView(context).apply {
            text = "Trash"
            textSize = 21f
            setTextColor(Color.BLACK)
            setTypeface(null, android.graphics.Typeface.BOLD)
        }, LayoutParams(0, -2, 1f))
        header.addView(select, LayoutParams(-2, dp(48)))
        addView(header, LayoutParams(-1, -2).apply { setMargins(dp(12), 0, dp(12), 0) })
        addView(message, LayoutParams(-1, 0, 1f))
        addView(grid, LayoutParams(-1, 0, 1f))
        addView(actions, LayoutParams(-1, -2).apply { setMargins(dp(12), 0, dp(12), 0) })
        updateControls()
    }

    fun refresh(showLoading: Boolean = true, count: (Int?) -> Unit) {
        val token = ++generation
        if (showLoading) {
            message.text = "Loading trash…"
            message.visibility = VISIBLE
            grid.visibility = GONE
        }
        worker.execute {
            val result = runCatching { query() }
            val tiles = result.getOrDefault(emptyList()).map {
                GalleryView.TrashTile(it.uri, it.video, it.name, age(it))
            }
            post {
                if (token != generation) return@post
                photos = result.getOrDefault(emptyList())
                selected.retainAll(photos.map { it.uri }.toSet())
                if (photos.isEmpty()) selecting = false
                grid.showTrash(tiles)
                gridSelectionChanged()
                message.text = if (result.isFailure) "Could not load Trash" else "Trash is empty"
                message.visibility = if (photos.isEmpty()) VISIBLE else GONE
                grid.visibility = if (photos.isEmpty()) GONE else VISIBLE
                updateControls()
                count(if (result.isSuccess) photos.size else null)
            }
        }
    }

    private fun query(): List<Item> {
        val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_EXPIRES, MediaStore.MediaColumns.VOLUME_NAME)
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
        }
        return buildList {
            for (video in listOf(false, true)) {
                val collection = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                checkNotNull(context.contentResolver.query(collection, projection, args, null)).use { cursor ->
                    while (cursor.moveToNext()) {
                        val volume = cursor.getString(3)
                        val base = if (video) MediaStore.Video.Media.getContentUri(volume) else MediaStore.Images.Media.getContentUri(volume)
                        val name = cursor.getString(1) ?: if (video) "Video" else "Photo"
                        val id = cursor.getLong(0)
                        add(Item(ContentUris.withAppendedId(base, id), name, cursor.getLong(2), video, "$volume/$id"))
                    }
                }
            }
        }.sortedBy { it.expires }
    }

    fun recordMove(uri: Uri) {
        if (worker.isShutdown) return
        val now = System.currentTimeMillis() / 1000
        worker.execute {
            runCatching {
                val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.VOLUME_NAME,
                    MediaStore.MediaColumns.DATE_EXPIRES)
                val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY) }
                context.contentResolver.query(uri, projection, args, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val key = "${cursor.getString(1)}/${cursor.getLong(0)}"
                        dates.edit().putString(key, "${cursor.getLong(2)}:$now").apply()
                    }
                }
            }
        }
    }

    private fun age(item: Item): String {
        val now = System.currentTimeMillis() / 1000
        val recorded = dates.getString(item.key, null)?.split(':', limit = 2)
        val moved = recorded?.takeIf { it.firstOrNull()?.toLongOrNull() == item.expires }
            ?.getOrNull(1)?.toLongOrNull()
        if (moved != null) {
            val days = ((now - moved).coerceAtLeast(0)) / 86400
            return if (days == 1L) "1 day elapsed" else "$days days elapsed"
        }
        if (item.expires <= 0) return "In Trash"
        val days = ceil((item.expires - now) / 86400.0).toLong()
        return when {
            days <= 0 -> "Expires soon"
            days == 1L -> "1 day left"
            else -> "$days days left"
        }
    }

    private fun gridSelectionChanged() = grid.markTrashSelection(selected)

    fun close() {
        generation++
        worker.shutdownNow()
        grid.close()
    }

    fun clearSelection() {
        selected.clear()
        selecting = false
        updateControls()
        gridSelectionChanged()
    }

    private fun toggleSelection() {
        selecting = !selecting
        selected.clear()
        updateControls()
        gridSelectionChanged()
    }

    private fun updateControls() {
        select.visibility = if (photos.isNotEmpty()) VISIBLE else GONE
        select.text = if (selecting) "Cancel" else "Select"
        actions.visibility = if (selected.isNotEmpty()) VISIBLE else GONE
    }

    private fun button(title: String, textColor: Int, fill: Int = Color.TRANSPARENT) = Button(context).apply {
        text = title
        isAllCaps = false
        textSize = 14f
        setTextColor(textColor)
        setPadding(dp(10), 0, dp(10), 0)
        stateListAnimator = null
        background = RippleDrawable(ColorStateList.valueOf(0x33888888), rounded(fill), rounded(Color.WHITE))
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density + 0.5f).toInt()
    private fun rounded(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(14).toFloat() }

}
