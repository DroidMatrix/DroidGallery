package org.droidmatrix.droidgallery

import android.animation.ValueAnimator
import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.graphics.Typeface
import android.widget.LinearLayout
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.OneShotPreDrawListener
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

/** Shared thumbnail grid. Local media metadata is indexed off the UI thread. */
class GalleryView(
    context: Context,
    private val onOpen: (Uri, Boolean) -> Unit,
    private val onHold: ((Uri, ImageView, Float?, Float?) -> PhotoQuickActions?)? = null,
    private val bottomPaddingDp: Int = 88,
    private val homeTimeline: Boolean = false
) : FrameLayout(context) {
    data class TrashTile(val uri: Uri, val video: Boolean, val name: String, val age: String)

    private data class Media(
        val uri: Uri, val video: Boolean, val ratio: Float, val trash: TrashTile? = null,
        val timestamp: Long = 0
    )
    private enum class Mode(val label: String) { ALL("All"), DAYS("Days"), MONTHS("Months"), YEARS("Years") }
    private sealed interface Row {
        data class Header(val date: LocalDate, val label: String) : Row
        data class Tile(val item: Media, val period: LocalDate? = null, val caption: String? = null) : Row
    }
    private data class ScrollAnchor(val key: String, val offset: Int)
    private var restoredAnchors = emptyList<ScrollAnchor>()
    private var selectedTrash = emptySet<Uri>()
    private val worker = Executors.newSingleThreadExecutor()
    private var thumbnailOwner: GalleryView? = null
    private val thumbnails = Executors.newFixedThreadPool(2)
    private val cache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val media = mutableListOf<Media>()
    private val empty = TextView(context).apply { gravity = Gravity.CENTER; textSize = 15f; setTextColor(Color.DKGRAY) }
    private val rows = mutableListOf<Row>()
    private var mode = Mode.ALL
    private var scope: LocalDate? = null
    private var columns = 2
    private var pinchSpan = 0f
    private var pinchActive = false
    private var swipeX = 0f
    private var swipeY = 0f
    private var swipeStart = 0L
    private var swiping = false
    private var settling = false
    private var ignoreTouch = false
    private var swipeAnimator: ValueAnimator? = null
    private var indicatorAnimator: ValueAnimator? = null
    private val dateEasing = android.view.animation.PathInterpolator(.2f, 0f, 0f, 1f)
    private var indicatorPosition = 0f
    private var swipePreview: GalleryView? = null
    private var previewMode: Mode? = null
    private var anchor: Row.Tile? = null
    private var anchorTop = 0
    private val picker = LinearLayout(context)
    private val indicator = View(context)
    private val pickerFrame = FrameLayout(context)
    private val modeButtons = mutableListOf<TextView>()
    private val breadcrumb = TextView(context)
    private var selectionHeader: View? = null
    private var homeSelection: Set<Uri>? = null
    private val selectionAccent = 0xff6943e7.toInt()

    fun installSelectionHeader(header: View) {
        val panel = pickerFrame.parent as LinearLayout
        panel.addView(header, 0, LinearLayout.LayoutParams(-1, dp(48)))
        selectionHeader = header
        header.visibility = View.GONE
    }

    fun selectableMedia(): List<Uri> = mediaInScope().map { it.uri }

    fun setHomeSelection(selection: Set<Uri>?) {
        val old = homeSelection
        val changingMode = (old == null) != (selection == null)
        val atStart = changingMode && !grid.canScrollVertically(-1)
        homeSelection = selection
        selectionHeader?.visibility = if (selection == null) View.GONE else View.VISIBLE
        updateHomePadding()
        if (atStart && rows.isNotEmpty()) {
            (grid.layoutManager as StaggeredGridLayoutManager).scrollToPositionWithOffset(0, 0)
        }
        indicator.background = pillBackground(if (selection == null) 0xfffaf7f3.toInt() else selectionAccent)
        updateModeText(mode.ordinal.toFloat())
        grid.invalidate()
        rows.forEachIndexed { index, row ->
            if (row is Row.Tile && row.period == null &&
                ((old == null) != (selection == null) || (row.item.uri in old.orEmpty()) != (row.item.uri in selection.orEmpty()))) {
                adapter.notifyItemChanged(index)
            }
        }
    }

    private fun updateHomePadding() {
        val top = (if (scope == null) 76 else 112) + (if (homeSelection == null) 0 else 48)
        grid.setPadding(grid.paddingLeft, dp(top), grid.paddingRight, grid.paddingBottom)
    }
    private val grid: RecyclerView = object : RecyclerView(context) {
        override fun dispatchDraw(canvas: android.graphics.Canvas) {
            val saved = canvas.save()
            if (homeSelection != null) canvas.clipRect(0, paddingTop, width, height)
            super.dispatchDraw(canvas)
            canvas.restoreToCount(saved)
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (!homeTimeline) return super.dispatchTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_DOWN) ignoreTouch = settling
            if (ignoreTouch || settling) return true
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                pinchActive = false
                swiping = false
                swipeX = event.rawX
                swipeY = event.rawY
                swipeStart = event.eventTime
            }
            if (!pinchActive && event.actionMasked == MotionEvent.ACTION_MOVE && !swiping &&
                event.eventTime - swipeStart < 400 &&
                kotlin.math.abs(event.rawX - swipeX) > dp(32) &&
                kotlin.math.abs(event.rawX - swipeX) > kotlin.math.abs(event.rawY - swipeY) * 1.5f) {
                val cancel = MotionEvent.obtain(event)
                cancel.action = MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
                stopScroll()
                swiping = true
            }
            if (swiping) {
                if (event.actionMasked == MotionEvent.ACTION_MOVE) {
                    val delta = event.rawX - swipeX
                    val allowed = (delta < 0 && mode.ordinal < Mode.entries.lastIndex) ||
                        (delta > 0 && mode.ordinal > 0)
                    translationX = if (allowed) delta.coerceIn(-width.toFloat(), width.toFloat()) else delta * .18f
                    val next = (mode.ordinal + if (delta < 0) 1 else -1).coerceIn(0, Mode.entries.lastIndex)
                    if (allowed) {
                        ensureSwipePreview(Mode.entries[next])
                        swipePreview?.translationX = translationX + if (delta < 0) width else -width
                    } else {
                        clearSwipePreview()
                    }
                    val progress = if (allowed) (delta / width.coerceAtLeast(1)).coerceIn(-1f, 1f) else 0f
                    moveIndicator(mode.ordinal - progress, false)
                }
                when (event.actionMasked) {
                    MotionEvent.ACTION_UP -> {
                        val delta = event.rawX - swipeX
                        val target = previewMode?.takeIf {
                            kotlin.math.abs(delta) > dp(60) && (it.ordinal > mode.ordinal) == (delta < 0)
                        }
                        settleSwipe(target)
                    }
                    MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> settleSwipe(null)
                }
                return true
            }
            if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && !pinchActive) {
                val cancel = MotionEvent.obtain(event)
                cancel.action = MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
                stopScroll()
                pinchActive = true
                if (event.pointerCount == 2) {
                    pinchSpan = fingerSpan(event)
                    rememberPinchAnchor((event.getX(0) + event.getX(1)) / 2f, (event.getY(0) + event.getY(1)) / 2f)
                }
            }
            if (pinchActive && event.actionMasked == MotionEvent.ACTION_MOVE && event.pointerCount == 2) {
                resizeFromPinch(fingerSpan(event))
            }
            if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) pinchSpan = 0f
            return if (pinchActive) true else super.dispatchTouchEvent(event)
        }
    }
    private fun settleSwipe(target: Mode?) {
        swiping = false
        settling = true
        val start = grid.translationX
        val preview = swipePreview
        val previewStart = preview?.translationX ?: 0f
        val distance = grid.width.toFloat()
        val direction = if (previewStart >= start) -1 else 1
        val end = if (target == null) 0f else direction * distance
        val previewEnd = if (target == null) -direction * distance else 0f
        val pillStart = indicatorPosition
        val pillEnd = (target ?: mode).ordinal.toFloat()
        swipeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = (120 + 130 * kotlin.math.abs(end - start) / distance.coerceAtLeast(1f)).toLong()
            interpolator = dateEasing
            addUpdateListener { animator ->
                val fraction = animator.animatedValue as Float
                grid.translationX = start + (end - start) * fraction
                preview?.translationX = previewStart + (previewEnd - previewStart) * fraction
                moveIndicator(pillStart + (pillEnd - pillStart) * fraction, false)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (closed) return
                    if (target == null) {
                        clearSwipePreview()
                        settling = false
                    } else {
                        changeMode(target, fromSwipe = true)
                        OneShotPreDrawListener.add(grid) {
                            grid.translationX = 0f
                            clearSwipePreview()
                            settling = false
                        }
                    }
                }
            })
            start()
        }
    }

    private fun ensureSwipePreview(target: Mode) {
        if (previewMode == target) return
        clearSwipePreview()
        val parent = grid.parent as? FrameLayout ?: return
        val preview = GalleryView(context, { _, _ -> }, homeTimeline = true)
        preview.thumbnailOwner = this
        preview.homeSelection = homeSelection
        preview.updateHomePadding()
        preview.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        preview.mode = target
        preview.columns = columns
        (preview.grid.layoutManager as StaggeredGridLayoutManager).spanCount = columns
        preview.media.addAll(media)
        preview.rebuildRows()
        (preview.pickerFrame.parent as? View)?.visibility = View.GONE
        preview.isClickable = false
        preview.isFocusable = false
        parent.addView(preview, 0, LayoutParams(-1, -1))
        swipePreview = preview
        previewMode = target
    }

    private fun clearSwipePreview() {
        swipePreview?.let {
            it.animate().cancel()
            (it.parent as? ViewGroup)?.removeView(it)
            it.close()
        }
        swipePreview = null
        previewMode = null
    }

    private fun fingerSpan(event: MotionEvent): Float = kotlin.math.hypot(
        event.getX(1) - event.getX(0), event.getY(1) - event.getY(0)
    )

    private fun rememberPinchAnchor(x: Float, y: Float) {
        val target = grid.findChildViewUnder(x, y)?.takeIf {
            rows.getOrNull(grid.getChildAdapterPosition(it)) is Row.Tile
        } ?: (0 until grid.childCount).map(grid::getChildAt)
            .filter { rows.getOrNull(grid.getChildAdapterPosition(it)) is Row.Tile }
            .minByOrNull { kotlin.math.abs(it.y + it.height / 2f - y) }
        anchor = target?.let { rows.getOrNull(grid.getChildAdapterPosition(it)) as? Row.Tile }
        anchorTop = target?.top?.minus(grid.paddingTop) ?: 0
    }

    private fun resizeFromPinch(span: Float) {
        if (pinchSpan < dp(20) || anchor == null) return
        val next = when {
            span < pinchSpan * .76f -> columns + 1
            span > pinchSpan * 1.32f -> columns - 1
            else -> return
        }.coerceIn(2, 5)
        if (next == columns) return
        pinchSpan = span
        columns = next
        val manager = grid.layoutManager as StaggeredGridLayoutManager
        manager.spanCount = columns
        manager.invalidateSpanAssignments()
        val position = rows.indexOfFirst { it == anchor }
        if (position >= 0) manager.scrollToPositionWithOffset(position, anchorTop)
    }

    private val adapter = MediaAdapter()
    private var generation = 0
    @Volatile private var closed = false
    private var boardSource: Uri? = null
    private fun newLayout() = StaggeredGridLayoutManager(columns, StaggeredGridLayoutManager.VERTICAL)

    init {
        grid.layoutManager = newLayout()
        grid.adapter = adapter
        grid.clipToPadding = false
        if (homeTimeline) grid.setBackgroundColor(0xfff7f7f7.toInt())
        val p = (4 * resources.displayMetrics.density).toInt()
        grid.setPadding(p, p, p, (bottomPaddingDp * resources.displayMetrics.density).toInt())
        val list = FrameLayout(context)
        list.addView(grid, LayoutParams(-1, -1))
        list.addView(empty, LayoutParams(-1, -1))
        if (homeTimeline) {
            grid.setPadding(p, dp(76), p, (bottomPaddingDp * resources.displayMetrics.density).toInt())
            addView(list, LayoutParams(-1, -1))
            val panel = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                elevation = dp(8).toFloat()
            }
            picker.gravity = Gravity.CENTER_VERTICAL
            pickerFrame.background = pillBackground(0xff252526.toInt())
            indicator.background = pillBackground(0xfffaf7f3.toInt())
            pickerFrame.addView(indicator)
            pickerFrame.addView(picker, LayoutParams(-1, -1))
            pickerFrame.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                moveIndicator(mode.ordinal.toFloat(), false)
            }
            picker.setPadding(dp(3), dp(3), dp(3), dp(3))
            Mode.entries.forEach { choice ->
                val tab = TextView(context).apply {
                    text = choice.label
                    textSize = 16f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    isFocusable = true
                    setOnClickListener { changeMode(choice) }
                }
                modeButtons.add(tab)
                picker.addView(tab, LinearLayout.LayoutParams(0, dp(48), 1f))
            }
            panel.addView(pickerFrame, LinearLayout.LayoutParams(-1, dp(54)).apply { setMargins(dp(12), dp(4), dp(12), dp(4)) })
            breadcrumb.apply {
                textSize = 13f
                gravity = Gravity.CENTER_VERTICAL
                setTextColor(Color.DKGRAY)
                setPadding(dp(16), 0, dp(16), 0)
                isFocusable = true
                setOnClickListener {
                    val period = scope
                    if (mode == Mode.DAYS && period != null) changeMode(Mode.MONTHS, period.withDayOfYear(1))
                    else changeMode(Mode.YEARS)
                }
            }
            panel.addView(breadcrumb, LinearLayout.LayoutParams(-1, dp(36)))
            addView(panel, LayoutParams(-1, -2, Gravity.TOP))
            updatePicker()
        } else {
            addView(list, LayoutParams(-1, -1))
        }
    }

    private fun dp(n: Int) = (resources.displayMetrics.density * n + .5f).toInt()
    private fun pillBackground(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(24).toFloat() }

    private fun moveIndicator(position: Float, animate: Boolean) {
        val width = (pickerFrame.width - dp(6)).coerceAtLeast(0) / Mode.entries.size
        if (width == 0) return
        val params = indicator.layoutParams
        if (params.width != width || params.height != dp(48)) {
            params.width = width
            params.height = dp(48)
            indicator.layoutParams = params
        }
        indicator.y = dp(3).toFloat()
        val target = dp(3) + width * position.coerceIn(0f, Mode.entries.lastIndex.toFloat())
        indicatorAnimator?.cancel()
        if (animate && kotlin.math.abs(indicatorPosition - position) > .001f) {
            indicatorAnimator = ValueAnimator.ofFloat(indicatorPosition, position).apply {
                duration = 235
                interpolator = dateEasing
                addUpdateListener {
                    val value = it.animatedValue as Float
                    indicatorPosition = value
                    indicator.x = dp(3) + width * value
                    updateModeText(value)
                }
                start()
            }
        } else {
            indicatorPosition = position
            indicator.x = target
            updateModeText(position)
        }
    }

    private fun updateModeText(position: Float) {
        val active = kotlin.math.round(position).toInt().coerceIn(0, Mode.entries.lastIndex)
        modeButtons.forEachIndexed { index, tab ->
            val color = if (index == active && homeSelection == null) 0xff181819.toInt() else Color.WHITE
            if (tab.currentTextColor != color) tab.setTextColor(color)
        }
    }

    private fun changeMode(next: Mode, period: LocalDate? = null, fromSwipe: Boolean = false) {
        if ((next == mode && period == scope) || (settling && !fromSwipe)) return
        mode = next
        scope = period
        updatePicker()
        val manager = grid.layoutManager as StaggeredGridLayoutManager
        manager.invalidateSpanAssignments()
        rebuildRows()
        manager.scrollToPositionWithOffset(0, 0)
    }

    fun navigateUp(): Boolean {
        val period = scope ?: return false
        if (!homeTimeline) return false
        if (mode == Mode.DAYS) changeMode(Mode.MONTHS, period.withDayOfYear(1))
        else changeMode(Mode.YEARS)
        return true
    }

    private fun updatePicker() {
        modeButtons.forEachIndexed { index, tab ->
            val active = Mode.entries[index] == mode
            tab.isSelected = active
        }
        moveIndicator(mode.ordinal.toFloat(), true)
        val period = scope
        breadcrumb.visibility = if (period == null) View.GONE else View.VISIBLE
        if (homeTimeline) updateHomePadding()
        if (period != null) breadcrumb.text = "‹  " + if (mode == Mode.DAYS) monthLabel(period) else period.year.toString()
    }

    private fun monthLabel(date: LocalDate) = date.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault()))
    private fun day(item: Media, zone: ZoneId) = Instant.ofEpochMilli(item.timestamp).atZone(zone).toLocalDate()

    private fun mediaInScope(): List<Media> {
        val period = scope ?: return media
        val zone = ZoneId.systemDefault()
        return media.filter {
            val date = day(it, zone)
            date.year == period.year && (mode != Mode.DAYS || date.month == period.month)
        }
    }

    private fun rebuildRows(previousRows: List<Row>? = null) {
        rows.clear()
        if (!homeTimeline || mode == Mode.ALL) {
            media.forEach { rows.add(Row.Tile(it)) }
        } else {
            val zone = ZoneId.systemDefault()
            val today = LocalDate.now(zone)
            var previous: LocalDate? = null
            for (item in mediaInScope()) {
                val date = day(item, zone)
                val period = when (mode) {
                    Mode.DAYS -> date
                    Mode.MONTHS -> date.withDayOfMonth(1)
                    Mode.YEARS -> date.withDayOfYear(1)
                    else -> date
                }
                if (period != previous) {
                    if (mode == Mode.DAYS) {
                        val label = when (period) {
                            today -> "Today"
                            today.minusDays(1) -> "Yesterday"
                            else -> period.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
                        }
                        rows.add(Row.Header(period, label))
                    } else {
                        rows.add(Row.Tile(item, period, if (mode == Mode.MONTHS) monthLabel(period) else period.year.toString()))
                    }
                    previous = period
                }
                if (mode == Mode.DAYS) rows.add(Row.Tile(item))
            }
        }
        if (homeTimeline) {
            empty.text = if (media.isEmpty()) "No accessible photos or videos yet." else "No items in this period."
            empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        }
        if (previousRows == null) {
            adapter.notifyDataSetChanged()
        } else {
            DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize() = previousRows.size
                override fun getNewListSize() = rows.size
                override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                    rowKey(previousRows[oldItemPosition]) == rowKey(rows[newItemPosition])
                override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                    previousRows[oldItemPosition] == rows[newItemPosition]
            }, false).dispatchUpdatesTo(adapter)
        }
    }

    private fun rowKey(row: Row): String = when (row) {
        is Row.Header -> "date:${row.date}"
        is Row.Tile -> row.period?.let { "period:$it" } ?: row.item.uri.toString()
    }

    private fun visibleAnchors(): List<ScrollAnchor> = (0 until grid.childCount)
        .map(grid::getChildAt)
        .filter { it.bottom > grid.paddingTop && it.top < grid.height - grid.paddingBottom }
        .sortedWith(compareBy<View> { it.top }.thenBy { it.left })
        .mapNotNull { child ->
            rows.getOrNull(grid.getChildAdapterPosition(child))?.let {
                ScrollAnchor(rowKey(it), child.top - grid.paddingTop)
            }
        }

    fun saveHomeState(state: Bundle) {
        val anchors = visibleAnchors().ifEmpty { restoredAnchors }
        state.putString("homeMode", mode.name)
        state.putString("homeScope", scope?.toString())
        state.putInt("homeColumns", columns)
        state.putStringArrayList("homeAnchorKeys", ArrayList(anchors.map { it.key }))
        state.putIntArray("homeAnchorOffsets", anchors.map { it.offset }.toIntArray())
    }

    fun restoreHomeState(state: Bundle?) {
        if (state == null) return
        mode = Mode.entries.firstOrNull { it.name == state.getString("homeMode") } ?: Mode.ALL
        scope = state.getString("homeScope")?.let(LocalDate::parse)
        columns = state.getInt("homeColumns", 2).coerceIn(2, 5)
        (grid.layoutManager as StaggeredGridLayoutManager).spanCount = columns
        val keys = state.getStringArrayList("homeAnchorKeys").orEmpty()
        val offsets = state.getIntArray("homeAnchorOffsets") ?: IntArray(0)
        restoredAnchors = keys.zip(offsets.toList(), ::ScrollAnchor)
        updatePicker()
    }

    private fun replaceHomeItems(items: List<Media>) {
        if (items == media && rows.isNotEmpty()) return
        val previousRows = rows.toList()
        val anchors = visibleAnchors().ifEmpty { restoredAnchors }
        media.clear()
        media.addAll(items)
        rebuildRows(previousRows)
        if (rows.isEmpty()) return
        restoredAnchors = emptyList()
        val manager = grid.layoutManager as StaggeredGridLayoutManager
        var anchorPosition = -1
        for (anchor in anchors) {
            val position = rows.indexOfFirst { rowKey(it) == anchor.key }
            if (position >= 0) {
                anchorPosition = position
                // A tall, partially visible tile can start far above the viewport.
                // Avoid restoring it completely outside the new layout.
                val offset = anchor.offset.coerceIn(-grid.height / 2, grid.height / 2)
                manager.scrollToPositionWithOffset(position, offset)
                break
            }
        }
        val fallbackPosition = anchorPosition.coerceAtLeast(0)
        grid.post {
            if (!closed && rows.isNotEmpty() && grid.visibility == View.VISIBLE &&
                (grid.layoutManager as? StaggeredGridLayoutManager)
                    ?.findFirstVisibleItemPositions(null)?.all { it == RecyclerView.NO_POSITION } == true) {
                grid.layoutManager = newLayout().apply {
                    scrollToPositionWithOffset(fallbackPosition.coerceAtMost(rows.lastIndex), 0)
                }
            }
        }
    }

    fun removeTrashed(uri: Uri) = removeTrashed(setOf(uri))

    fun removeTrashed(uris: Set<Uri>) {
        val ids = uris.map(ContentUris::parseId).toSet()
        val items = media.filterNot { ContentUris.parseId(it.uri) in ids }
        if (items.size != media.size) {
            generation++
            replaceHomeItems(items)
        }
    }

    fun adjacentPhoto(uri: Uri, direction: Int): Uri? {
        val items = if (homeTimeline) mediaInScope() else media
        val index = items.indexOfFirst { it.uri == uri }
        if (index < 0) return null
        var next = index + direction
        while (next in items.indices) {
            if (!items[next].video) return items[next].uri
            next += direction
        }
        return null
    }

    fun reload() {
        if (closed) return
        val token = ++generation
        if (media.isEmpty()) {
            empty.text = "Loading photos and videos…"
            empty.visibility = View.VISIBLE
        }
        worker.execute {
            val result = runCatching { readLibrary() }
            post {
                if (closed || token != generation) return@post
                if (result.isSuccess) {
                    replaceHomeItems(result.getOrThrow())
                } else if (media.isEmpty()) {
                    empty.text = "Could not load media. Check photo access and try again."
                    empty.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun readLibrary(): List<Media> {
        val files = MediaStore.Files.getContentUri("external")
        val type = MediaStore.Files.FileColumns.MEDIA_TYPE
        val selection = "$type IN (?, ?)" + if (Build.VERSION.SDK_INT >= 29) " AND ${MediaStore.MediaColumns.IS_PENDING}=0" else ""
        val arguments = arrayOf(MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(), MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString())
        val projection = arrayOf(MediaStore.MediaColumns._ID, type, MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT,
            MediaStore.Images.ImageColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_ADDED)
        return checkNotNull(context.contentResolver.query(files, projection, selection, arguments, null)).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    if (Thread.currentThread().isInterrupted) break
                    val id = cursor.getLong(0)
                    val video = cursor.getInt(1) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    val width = cursor.getInt(2)
                    val height = cursor.getInt(3)
                    val ratio = if (width > 0 && height > 0) (height.toFloat() / width).coerceIn(0.125f, 8f) else 1f
                    val captured = cursor.getLong(4)
                    val timestamp = if (captured > 0) captured else cursor.getLong(5).coerceAtLeast(0) * 1000
                    add(Media(ContentUris.withAppendedId(base, id), video, ratio, timestamp = timestamp))
                }
            }.sortedWith(compareByDescending<Media> { it.timestamp }.thenByDescending { ContentUris.parseId(it.uri) })
        }
    }

    private fun boardRatio(member: BoardsStore.Member): Float {
        return runCatching {
            val dimensions = if (member.video) {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, member.uri)
                    val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                    val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                    if (rotation == 90 || rotation == 270) height to width else width to height
                } finally {
                    retriever.release()
                }
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(member.uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                val orientation = context.contentResolver.openInputStream(member.uri)?.use {
                    ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                }
                if (orientation in listOf(ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_ROTATE_270,
                        ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_TRANSVERSE)) {
                    bounds.outHeight to bounds.outWidth
                } else bounds.outWidth to bounds.outHeight
            }
            if (dimensions.first > 0 && dimensions.second > 0)
                (dimensions.second.toFloat() / dimensions.first).coerceIn(0.125f, 8f)
            else 1f
        }.getOrDefault(1f)
    }

    fun showBoard(id: Uri, members: () -> List<BoardsStore.Member>) {
        if (closed) return
        val changed = boardSource != id
        boardSource = id
        val token = ++generation
        if (changed) {
            media.clear()
            rebuildRows()
            empty.text = "Loading board…"
            empty.visibility = View.VISIBLE
        }
        worker.execute {
            val result = runCatching { members().map { Media(it.uri, it.video, boardRatio(it)) } }
            post {
                if (closed || token != generation) return@post
                val items = result.getOrDefault(emptyList())
                if (changed || media != items) {
                    // A layout manager remembers the old scroll anchor and column assignments,
                    // even when its adapter was briefly empty while switching boards.
                    grid.layoutManager = newLayout()
                    media.clear()
                    media.addAll(items)
                    rebuildRows()
                }
                empty.text = if (result.isFailure) "Could not read this board." else
                    "No items yet. Hold a photo or video on Home to move it here."
                empty.visibility = if (media.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    fun showTrash(items: List<TrashTile>) {
        generation++
        val next = items.map { Media(it.uri, it.video, 0f, it) }
        if (media.map { it.uri } != next.map { it.uri }) grid.layoutManager = newLayout()
        media.clear()
        media.addAll(next)
        empty.visibility = View.GONE
        rebuildRows()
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
        rebuildRows()
        cache.evictAll()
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
    fun close() {
        closed = true
        swipeAnimator?.cancel()
        indicatorAnimator?.cancel()
        clearSwipePreview()
        generation++
        worker.shutdownNow()
        thumbnails.shutdownNow()
        cache.evictAll()
    }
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

    private class Heading(view: TextView) : RecyclerView.ViewHolder(view)

    private inner class MediaAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) 1 else 0
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            if (viewType == 1) return Heading(TextView(parent.context).apply {
                setTextColor(0xff181819.toInt())
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(6), dp(12), dp(4), dp(7))
                layoutParams = StaggeredGridLayoutManager.LayoutParams(-1, -2).apply { isFullSpan = true }
            })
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
            val check = pill("✓", Color.WHITE, selectionAccent).apply {
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                includeFontPadding = false
                setPadding(0, 0, 0, 0)
            }
            cell.addView(age, LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
                topMargin = p * 2; marginStart = p * 2
            })
            cell.addView(check, LayoutParams(dp(26), dp(26), Gravity.TOP or Gravity.END).apply {
                topMargin = p * 2; marginEnd = p * 2
            })
            return Holder(cell, image, badge, age, check)
        }
        override fun onBindViewHolder(viewHolder: RecyclerView.ViewHolder, position: Int) {
            val row = rows[position]
            if (viewHolder is Heading && row is Row.Header) {
                (viewHolder.itemView as TextView).text = row.label
                return
            }
            val holder = viewHolder as Holder
            val tile = row as Row.Tile
            val item = tile.item
            val key = item.uri.toString()
            holder.key = key
            holder.cell.ratio = if (item.ratio > 0f) item.ratio else 1f
            holder.cell.setOnClickListener {
                when {
                    tile.period == null -> onOpen(item.uri, item.video)
                    mode == Mode.YEARS -> changeMode(Mode.MONTHS, tile.period)
                    mode == Mode.MONTHS -> changeMode(Mode.DAYS, tile.period)
                }
            }
            if (tile.period == null && homeSelection == null) bindQuickActions(holder, item) else {
                holder.cell.setOnTouchListener(null)
                holder.cell.setOnLongClickListener(null)
                holder.cell.isLongClickable = false
            }
            holder.badge.visibility = if (item.video && tile.period == null) View.VISIBLE else View.GONE
            val trash = item.trash
            val selecting = homeSelection != null && tile.period == null
            val selected = item.uri in selectedTrash || (selecting && item.uri in homeSelection.orEmpty())
            holder.cell.isSelected = selected
            holder.cell.contentDescription = tile.caption ?: trash?.let { "${it.name}, ${it.age}" + if (selected) ", selected" else "" }
            holder.age.text = tile.caption ?: trash?.age
            holder.age.visibility = if (trash == null && tile.caption == null) View.GONE else View.VISIBLE
            holder.image.foreground = if (selecting && selected) GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(0x196943e7)
                setStroke(dp(3), selectionAccent)
            } else null
            holder.check.text = if (selected) "✓" else ""
            holder.check.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (selected) selectionAccent else 0x59000000)
                if (!selected) setStroke(dp(2), Color.WHITE)
            }
            holder.check.visibility = if (selected || selecting) View.VISIBLE else View.GONE
            holder.image.contentDescription = if (trash != null) null else if (item.video) "Video thumbnail" else "Photo thumbnail"
            val owner = thumbnailOwner ?: this@GalleryView
            val cached = owner.cache.get(key)
            holder.image.setImageBitmap(cached)
            if (cached != null) {
                updateRatio(holder, item, cached)
                return
            }
            owner.thumbnails.execute {
                if (closed) return@execute
                val bitmap = if (item.video) {
                    val size = if (item.ratio > 0f) Size(480, (480 * item.ratio).toInt().coerceIn(60, 1200)) else Size(480, 480)
                    videoThumbnail(context, item.uri, size)
                } else runCatching { decodePhoto(item.uri) }.getOrNull()
                if (bitmap != null && !owner.closed) {
                    owner.cache.put(key, bitmap)
                    holder.image.post {
                        if (!closed && holder.key == key) {
                            updateRatio(holder, item, bitmap)
                            holder.image.setImageBitmap(bitmap)
                        }
                    }
                }
            }
        }

        private fun updateRatio(holder: Holder, item: Media, bitmap: Bitmap) {
            if (item.ratio <= 0f && bitmap.width > 0) {
                holder.cell.ratio = (bitmap.height.toFloat() / bitmap.width).coerceIn(0.125f, 8f)
            }
        }

        override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
            if (holder is Holder) { holder.key = null; holder.image.setImageDrawable(null) }
        }
    }
}
