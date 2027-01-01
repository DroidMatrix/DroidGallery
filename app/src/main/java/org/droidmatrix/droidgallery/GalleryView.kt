package org.droidmatrix.droidgallery

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

/** Media metadata is read a page at a time; original images are never copied. */
class GalleryView(context: Context) : FrameLayout(context) {
    private data class Media(val uri: Uri, val id: Long, val video: Boolean)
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
    private var hasMore = true
    private var offset = 0
    private val pageSize = 80
    private var closed = false
    init {
        grid.layoutManager = GridLayoutManager(context, 2)
        grid.adapter = adapter
        grid.clipToPadding = false
        val p = (4 * resources.displayMetrics.density).toInt()
        grid.setPadding(p, p, p, (88 * resources.displayMetrics.density).toInt())
        grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if ((recyclerView.layoutManager as GridLayoutManager).findLastVisibleItemPosition() >= media.size - 12) loadNext()
            }
        })
        addView(grid, LayoutParams(-1, -1))
        addView(empty, LayoutParams(-1, -1))
    }
    fun reload() {
        generation++; media.clear(); adapter.notifyDataSetChanged(); offset = 0; hasMore = true; loading = false
        empty.text = "Loading photos…"; empty.visibility = View.VISIBLE
        loadNext()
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
                val cursor = context.contentResolver.query(files, arrayOf(MediaStore.MediaColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE), selection, arguments,
                    "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${MediaStore.MediaColumns._ID} DESC") ?: error("Media unavailable")
                cursor.use {
                    val idColumn = it.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val typeColumn = it.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                    if (currentOffset > 0) it.moveToPosition(currentOffset - 1)
                    while (page.size < pageSize && it.moveToNext()) {
                        val id = it.getLong(idColumn)
                        val video = it.getInt(typeColumn) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                        val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                        page.add(Media(ContentUris.withAppendedId(base, id), id, video))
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
    fun close() { closed = true; generation++; worker.shutdownNow(); thumbnails.shutdownNow(); cache.evictAll() }
    private inner class Holder(val cell: FrameLayout, val image: ImageView, val badge: TextView) : RecyclerView.ViewHolder(cell) { var key: String? = null }
    private inner class MediaAdapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = media.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val cell = object : FrameLayout(parent.context) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val size = MeasureSpec.getSize(widthMeasureSpec)
                    super.onMeasure(MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY))
                }
            }
            val p = (3 * resources.displayMetrics.density).toInt(); cell.setPadding(p, p, p, p)
            cell.layoutParams = RecyclerView.LayoutParams(-1, -2)
            val image = ImageView(parent.context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0xffe8e8e8.toInt()) }
            val badge = TextView(parent.context).apply { text = "▶"; setTextColor(Color.WHITE); textSize = 18f; setShadowLayer(3f, 0f, 1f, Color.BLACK); gravity = Gravity.CENTER }
            cell.addView(image, LayoutParams(-1, -1)); cell.addView(badge, LayoutParams((36 * resources.displayMetrics.density).toInt(), (36 * resources.displayMetrics.density).toInt(), Gravity.BOTTOM or Gravity.END))
            return Holder(cell, image, badge)
        }
        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = media[position]; val key = item.uri.toString(); holder.key = key
            holder.badge.visibility = if (item.video) View.VISIBLE else View.GONE
            holder.image.contentDescription = if (item.video) "Video thumbnail" else "Photo thumbnail"
            holder.image.setImageBitmap(cache.get(key))
            if (cache.get(key) == null) thumbnails.execute {
                val bitmap = try {
                    if (Build.VERSION.SDK_INT >= 29) context.contentResolver.loadThumbnail(item.uri, Size(480, 480), null)
                    else if (item.video) @Suppress("DEPRECATION") MediaStore.Video.Thumbnails.getThumbnail(context.contentResolver, item.id, MediaStore.Video.Thumbnails.MINI_KIND, null)
                    else @Suppress("DEPRECATION") MediaStore.Images.Thumbnails.getThumbnail(context.contentResolver, item.id, MediaStore.Images.Thumbnails.MINI_KIND, null)
                } catch (_: Exception) { null }
                if (bitmap != null && !closed) { cache.put(key, bitmap); holder.image.post { if (!closed && holder.key == key) holder.image.setImageBitmap(bitmap) } }
            }
        }
        override fun onViewRecycled(holder: Holder) { holder.key = null; holder.image.setImageDrawable(null) }
    }
}
