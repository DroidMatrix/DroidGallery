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
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors
import kotlin.math.ceil

@RequiresApi(30)
class TrashView(
    context: Context,
    onBack: () -> Unit,
    private val onAction: (List<Uri>, Boolean) -> Unit
) : LinearLayout(context) {
    private data class Item(val uri: Uri, val name: String, val expires: Long, val video: Boolean)
    private val worker = Executors.newSingleThreadExecutor()
    private val thumbnails = Executors.newFixedThreadPool(2)
    private var generation = 0
    private var photos = emptyList<Item>()
    private val selected = linkedSetOf<Uri>()
    private var selecting = false
    private val message = TextView(context).apply { gravity = Gravity.CENTER; textSize = 15f }
    private val adapter = PhotoAdapter()
    private val grid = RecyclerView(context).apply {
        layoutManager = GridLayoutManager(context, 2)
        adapter = this@TrashView.adapter
    }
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
        setPadding(dp(12), dp(6), dp(12), dp(12))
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
        addView(header)
        addView(message, LayoutParams(-1, 0, 1f))
        addView(grid, LayoutParams(-1, 0, 1f))
        addView(actions)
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
            post {
                if (token != generation) return@post
                photos = result.getOrDefault(emptyList())
                selected.retainAll(photos.map { it.uri }.toSet())
                if (photos.isEmpty()) selecting = false
                adapter.notifyDataSetChanged()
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
                        add(Item(ContentUris.withAppendedId(base, cursor.getLong(0)), name, cursor.getLong(2), video))
                    }
                }
            }
        }.sortedBy { it.expires }
    }

    fun close() {
        generation++
        worker.shutdownNow()
        thumbnails.shutdownNow()
    }

    fun clearSelection() {
        selected.clear()
        selecting = false
        updateControls()
    }

    private fun toggleSelection() {
        selecting = !selecting
        selected.clear()
        updateControls()
        adapter.notifyDataSetChanged()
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

    private inner class Holder(val tile: LinearLayout, val image: ImageView, val info: TextView) : RecyclerView.ViewHolder(tile) {
        var bound: Uri? = null
    }

    private inner class PhotoAdapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = photos.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val tile = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(4), dp(4), dp(4), dp(8))
                layoutParams = RecyclerView.LayoutParams(-1, -2)
            }
            val image = ImageView(context).apply {
                background = rounded(0xffe8e3df.toInt())
                clipToOutline = true
                scaleType = ImageView.ScaleType.CENTER_CROP
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val info = TextView(context).apply { textSize = 13f; setPadding(dp(2), dp(4), 0, 0) }
            tile.addView(image, LayoutParams(-1, dp(132)))
            tile.addView(info, LayoutParams(-1, -2))
            return Holder(tile, image, info)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val photo = photos[position]
            holder.bound = photo.uri
            val days = ceil((photo.expires - System.currentTimeMillis() / 1000.0) / 86400).toLong().coerceAtLeast(0)
            val expiry = when {
                photo.expires <= 0 -> "In Trash"
                days == 0L -> "Expires soon"
                days == 1L -> "1 day left"
                else -> "$days days left"
            }
            val active = photo.uri in selected
            val prefix = if (active) "✓  " else if (photo.video) "▶  " else ""
            holder.info.text = prefix + expiry
            holder.tile.contentDescription = photo.name + if (active) ", selected" else ""
            holder.tile.isSelected = active
            holder.tile.setOnClickListener {
                if (photo.uri in selected) selected.remove(photo.uri)
                else if (selected.size < 2000) selected.add(photo.uri)
                selecting = true
                updateControls()
                val index = holder.bindingAdapterPosition
                if (index != RecyclerView.NO_POSITION) notifyItemChanged(index)
            }
            holder.image.setImageBitmap(null)
            if (thumbnails.isShutdown) return
            thumbnails.execute {
                val bitmap = runCatching {
                    context.contentResolver.loadThumbnail(photo.uri, Size(320, 320), null)
                }.getOrNull()
                holder.image.post { if (holder.bound == photo.uri) holder.image.setImageBitmap(bitmap) }
            }
        }

        override fun onViewRecycled(holder: Holder) {
            holder.bound = null
            holder.image.setImageBitmap(null)
        }
    }
}
