package org.droidmatrix.droidgallery

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

/** Media metadata is read a page at a time; original images are never copied. */
class GalleryView(
    context: Context,
    private val onOpen: (Uri, Boolean) -> Unit,
    private val onHold: ((Uri, ImageView, Float?, Float?) -> PhotoQuickActions?)? = null,
    private val bottomPaddingDp: Int = 88
) : FrameLayout(context) {
    data class TrashTile(val uri: Uri, val video: Boolean, val name: String, val age: String)

    private data class Media(val uri: Uri, val video: Boolean, val ratio: Float, val trash: TrashTile? = null)
    private var selectedTrash = emptySet<Uri>()
    private val worker = Executors.newSingleThreadExecutor()
    private val thumbnails = Executors.newFixedThreadPool(2)
    private val cache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val media = mutableListOf<Media>()
    private val empty = TextView(context).apply { gravity = Gravity.CENTER; textSize = 15f; setTextColor(Color.DKGRAY) }
    private val grid = RecyclerView(context)
    private val adapter = MediaAdapter()
    private var generation = 0
    private var loading = false
    private var hasMore = false
    private var offset = 0
    private val pageSize = 80
    @Volatile private var closed = false
    private var boardSource: Uri? = null
    private fun newLayout() = StaggeredGridLayoutManager(2, StaggeredGridLayoutManager.VERTICAL)

    init {
        grid.layoutManager = newLayout()
        grid.adapter = adapter
        grid.clipToPadding = false
        val p = (4 * resources.displayMetrics.density).toInt()
        grid.setPadding(p, p, p, (bottomPaddingDp * resources.displayMetrics.density).toInt())
        grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val last = (recyclerView.layoutManager as StaggeredGridLayoutManager).findLastVisibleItemPositions(null).maxOrNull() ?: -1
                if (last >= media.size - 12) loadNext()
            }
        })
        addView(grid, LayoutParams(-1, -1))
        addView(empty, LayoutParams(-1, -1))
    }
    fun adjacentPhoto(uri: Uri, direction: Int): Uri? {
        val index = media.indexOfFirst { it.uri == uri }
        if (index < 0) return null
        var next = index + direction
        while (next in media.indices) {
            if (!media[next].video) return media[next].uri
            next += direction
        }
        if (direction > 0 && hasMore) loadNext()
        return null
    }
    fun reload() {
        generation++; media.clear(); adapter.notifyDataSetChanged(); offset = 0; hasMore = true; loading = false
        empty.text = "Loading photos…"; empty.visibility = View.VISIBLE
        loadNext()
    }
    fun showBoard(id: Uri, members: () -> List<BoardsStore.Member>) {
        if (closed) return
        val changed = boardSource != id
        boardSource = id
        val token = ++generation
        hasMore = false
        loading = false
        if (changed) {
            media.clear()
            adapter.notifyDataSetChanged()
            empty.text = "Loading board…"
            empty.visibility = View.VISIBLE
        }
        worker.execute {
            val result = runCatching { members().map { Media(it.uri, it.video, 0f) } }
            post {
                if (closed || token != generation) return@post
                val items = result.getOrDefault(emptyList())
                if (changed || media != items) {
                    // A layout manager remembers the old scroll anchor and column assignments,
                    // even when its adapter was briefly empty while switching boards.
                    grid.layoutManager = newLayout()
                    media.clear()
                    media.addAll(items)
                    adapter.notifyDataSetChanged()
                }
                empty.text = if (result.isFailure) "Could not read this board." else
                    "No items yet. Hold a photo or video on Home to move it here."
                empty.visibility = if (media.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    fun showTrash(items: List<TrashTile>) {
        generation++
        hasMore = false
        loading = false
        val next = items.map { Media(it.uri, it.video, 0f, it) }
        if (media.map { it.uri } != next.map { it.uri }) grid.layoutManager = newLayout()
        media.clear()
        media.addAll(next)
        empty.visibility = View.GONE
        adapter.notifyDataSetChanged()
    }

    fun markTrashSelection(selection: Set<Uri>) {
        val changed = (selectedTrash - selection) + (selection - selectedTrash)
        selectedTrash = selection.toSet()
        media.forEachIndexed { index, item ->
            if (item.uri in changed) adapter.notifyItemChanged(index)
        }
    }

    fun clearBoard() {
        generation++
        boardSource = null
        media.clear()
        adapter.notifyDataSetChanged()
        cache.evictAll()
    }

    private fun loadNext() {
        if (closed || loading || !hasMore) return
        loading = true
        val token = generation
        val currentOffset = offset
        worker.execute {
            try {
                val files = MediaStore.Files.getContentUri("external")
                val selection = "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?)" + if (Build.VERSION.SDK_INT >= 29) " AND ${MediaStore.MediaColumns.IS_PENDING}=0" else ""
                val arguments = arrayOf(MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(), MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString())
                val page = mutableListOf<Media>()
                val cursor = context.contentResolver.query(files, arrayOf(MediaStore.MediaColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE, MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT), selection, arguments,
                    "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${MediaStore.MediaColumns._ID} DESC") ?: error("Media unavailable")
                cursor.use {
                    val idColumn = it.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val typeColumn = it.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                    val widthColumn = it.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)
                    val heightColumn = it.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)
                    if (currentOffset > 0) it.moveToPosition(currentOffset - 1)
                    while (page.size < pageSize && it.moveToNext()) {
                        val id = it.getLong(idColumn)
                        val video = it.getInt(typeColumn) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                        val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                        val width = it.getInt(widthColumn)
                        val height = it.getInt(heightColumn)
                        val ratio = if (width > 0 && height > 0) (height.toFloat() / width).coerceIn(0.125f, 8f) else 1f
                        page.add(Media(ContentUris.withAppendedId(base, id), video, ratio))
                    }
                }
                post {
                    if (closed || token != generation) return@post
                    val start = media.size; media.addAll(page); offset += page.size; hasMore = page.size == pageSize; loading = false
                    adapter.notifyItemRangeInserted(start, page.size)
                    empty.text = if (media.isEmpty()) "No accessible photos or videos yet." else ""
                    empty.visibility = if (media.isEmpty()) View.VISIBLE else View.GONE
                }
            } catch (_: Exception) {
                post { if (!closed && token == generation) { loading = false; hasMore = false; empty.text = "Could not load media. Check photo access and try again."; empty.visibility = View.VISIBLE } }
            }
        }
    }
    fun decodePhoto(uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= 28) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                var sample = 1
                while (maxOf(info.size.width, info.size.height) / sample > 1200) sample *= 2
                decoder.setTargetSampleSize(sample)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1200) sample *= 2
        val bitmap = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return null
        val orientation = try { context.contentResolver.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) } } catch (_: Exception) { null }
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(270f); matrix.postScale(-1f, 1f) }
        }
        return if (matrix.isIdentity) bitmap else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
    fun close() { closed = true; generation++; worker.shutdownNow(); thumbnails.shutdownNow(); cache.evictAll() }
    private class MediaCell(context: Context) : FrameLayout(context) {
        var ratio: Float = 1f
            set(value) { if (field != value) { field = value; requestLayout() } }
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val contentWidth = (width - paddingLeft - paddingRight).coerceAtLeast(1)
            val height = (contentWidth * ratio).toInt().coerceAtLeast(1) + paddingTop + paddingBottom
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        }
    }
    private inner class Holder(
        val cell: MediaCell,
        val image: ImageView,
        val badge: TextView,
        val age: TextView,
        val check: TextView
    ) : RecyclerView.ViewHolder(cell) { var key: String? = null }
    private fun bindQuickActions(holder: Holder, item: Media) {
        val cell = holder.cell
        cell.setOnTouchListener(null)
        cell.setOnLongClickListener(null)
        val openHold = onHold
        if (openHold == null) {
            cell.isLongClickable = false
            return
        }
        var downX: Float? = null
        var downY: Float? = null
        var menu: PhotoQuickActions? = null
        cell.setOnLongClickListener {
            menu = openHold(item.uri, holder.image, downX, downY)
            if (menu != null) cell.parent?.requestDisallowInterceptTouchEvent(true)
            menu != null
        }
        cell.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    menu?.drag(event.rawX, event.rawY)
                    menu != null
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                    downX = null
                    downY = null
                    val activeMenu = menu
                    if (activeMenu == null) false else {
                        if (event.actionMasked == MotionEvent.ACTION_UP) activeMenu.release(event.rawX, event.rawY)
                        else activeMenu.finish(null)
                        menu = null
                        cell.isPressed = false
                        cell.parent?.requestDisallowInterceptTouchEvent(false)
                        true
                    }
                }
                else -> menu != null
            }
        }
    }

    private inner class MediaAdapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = media.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val cell = MediaCell(parent.context)
            val p = (3 * resources.displayMetrics.density).toInt(); cell.setPadding(p, p, p, p)
            cell.layoutParams = RecyclerView.LayoutParams(-1, -2)
            val image = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = GradientDrawable().apply { setColor(0xffe8e8e8.toInt()); cornerRadius = 14 * resources.displayMetrics.density }
                clipToOutline = true
            }
            val badge = TextView(parent.context).apply { text = "▶"; setTextColor(Color.WHITE); textSize = 18f; setShadowLayer(3f, 0f, 1f, Color.BLACK); gravity = Gravity.CENTER }
            cell.addView(image, LayoutParams(-1, -1)); cell.addView(badge, LayoutParams((36 * resources.displayMetrics.density).toInt(), (36 * resources.displayMetrics.density).toInt(), Gravity.BOTTOM or Gravity.END))
            fun pill(text: String, foreground: Int, fill: Int) = TextView(parent.context).apply {
                this.text = text
                textSize = 11f
                setTextColor(foreground)
                gravity = Gravity.CENTER
                setSingleLine()
                maxWidth = (110 * resources.displayMetrics.density).toInt()
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(7 * p / 3, p, 7 * p / 3, p)
                background = GradientDrawable().apply { setColor(fill); cornerRadius = 4f * p }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                visibility = View.GONE
            }
            val age = pill("", Color.WHITE, 0xe6181819.toInt())
            val check = pill("✓", Color.BLACK, 0xfffaf7f3.toInt())
            cell.addView(age, LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
                topMargin = p * 2; marginStart = p * 2
            })
            cell.addView(check, LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
                topMargin = p * 2; marginEnd = p * 2
            })
            return Holder(cell, image, badge, age, check)
        }
        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = media[position]; val key = item.uri.toString(); holder.key = key
            holder.cell.ratio = if (item.ratio > 0f) item.ratio else 1f
            holder.cell.setOnClickListener { onOpen(item.uri, item.video) }
            bindQuickActions(holder, item)
            holder.badge.visibility = if (item.video) View.VISIBLE else View.GONE
            val trash = item.trash
            val selected = item.uri in selectedTrash
            holder.cell.isSelected = selected
            holder.cell.contentDescription = trash?.let { "${it.name}, ${it.age}" + if (selected) ", selected" else "" }
            holder.age.text = trash?.age
            holder.age.visibility = if (trash == null) View.GONE else View.VISIBLE
            holder.check.visibility = if (selected) View.VISIBLE else View.GONE
            holder.image.contentDescription = if (trash != null) null else if (item.video) "Video thumbnail" else "Photo thumbnail"
            val cached = cache.get(key)
            holder.image.setImageBitmap(cached)
            if (cached != null) {
                updateRatio(holder, item, cached)
                return
            }
            val token = generation
            thumbnails.execute {
                val bitmap = if (item.video) {
                    val size = if (item.ratio > 0f) Size(480, (480 * item.ratio).toInt().coerceIn(60, 1200)) else Size(480, 480)
                    videoThumbnail(context, item.uri, size)
                } else runCatching { decodePhoto(item.uri) }.getOrNull()
                if (bitmap != null && !closed) {
                    cache.put(key, bitmap)
                    holder.image.post {
                        if (!closed && token == generation && holder.key == key) {
                            updateRatio(holder, item, bitmap)
                            holder.image.setImageBitmap(bitmap)
                        }
                    }
                }
            }
        }

        private fun updateRatio(holder: Holder, item: Media, bitmap: Bitmap) {
            if ((!item.video || item.ratio <= 0f) && bitmap.width > 0) {
                holder.cell.ratio = (bitmap.height.toFloat() / bitmap.width).coerceIn(0.125f, 8f)
            }
        }

        override fun onViewRecycled(holder: Holder) { holder.key = null; holder.image.setImageDrawable(null) }
    }
}
