package org.droidmatrix.droidgallery

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

class PhotoViewer(context: Context, initialUri: Uri, private val load: (Uri) -> Bitmap?, private val neighbor: (Uri, Int) -> Uri?, private val addToBoard: (Uri) -> Unit, private val moveToTrash: (Uri) -> Unit, private val close: () -> Unit) : FrameLayout(context) {
    private var uri = initialUri
    private val backdrop = ColorDrawable(Color.BLACK)
    private val photo = ImageView(context).apply { scaleType = ImageView.ScaleType.MATRIX; contentDescription = "Photo" }
    private val imageTransform = Matrix()
    private var zoom = 1f
    private var previousX = 0f
    private var previousY = 0f
    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            if (photo.drawable == null) return false
            animation?.cancel(); photo.animate().cancel(); applyDrag(0f); photo.translationX = 0f
            gesture = 3
            return true
        }
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val next = (zoom * detector.scaleFactor).coerceIn(1f, 4f)
            val factor = next / zoom
            imageTransform.postScale(factor, factor, detector.focusX, detector.focusY)
            zoom = next
            constrainImage()
            return true
        }
    })
    private val topHeight = dp(56)
    private val hudHeight = dp(60)
    private val hudBottomInset = dp(16)
    private val mediaGap = dp(10)
    private val top = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(0x66000000) }
    private val bottom = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(6), 0, dp(6), 0); background = GradientDrawable().apply { setColor(0xee18181a.toInt()); cornerRadius = dp(32).toFloat() } }
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var gesture = 0 // 1 vertical, 2 horizontal
    private var controlsVisible = true
    private var active = true
    private var loadId = 0
    private var animation: ValueAnimator? = null
    init {
        background = backdrop; isClickable = true
        addView(photo, LayoutParams(-1, -1))
        val back = ImageView(context).apply { setImageResource(R.drawable.ic_arrow_left); setColorFilter(Color.WHITE); setPadding(dp(16), dp(16), dp(16), dp(16)); contentDescription = "Back"; setOnClickListener { close() } }
        top.addView(back, LinearLayout.LayoutParams(dp(56), dp(56)))
        addView(top, LayoutParams(-1, topHeight, Gravity.TOP))
        fun action(label: String, iconId: Int, enabled: Boolean = true, block: () -> Unit) {
            val color = if (enabled) Color.WHITE else 0xff9b9b9b.toInt()
            val item = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                contentDescription = if (enabled) label else "$label, unavailable"
                isFocusable = enabled
                isEnabled = enabled
                if (enabled) setOnClickListener { block() }
            }
            val icon = ImageView(context).apply {
                setImageResource(iconId)
                setColorFilter(color)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val caption = TextView(context).apply {
                text = label
                textSize = 12f
                setTextColor(color)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            item.addView(icon, LinearLayout.LayoutParams(dp(22), dp(22)))
            item.addView(caption, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
            bottom.addView(item, LinearLayout.LayoutParams(0, -1, 1f))
        }
        action("Share", R.drawable.ic_share_2) { sharePhoto(context, uri) }
        action("Board", R.drawable.ic_bookmark) { addToBoard(uri) }
        action("Details", R.drawable.ic_info) { showPhotoDetails(context, uri) }
        action("Delete", R.drawable.ic_trash, Build.VERSION.SDK_INT >= 30) {
            if (Build.VERSION.SDK_INT >= 30) moveToTrash(uri)
        }
        addView(bottom, LayoutParams(-1, hudHeight, Gravity.BOTTOM).apply { setMargins(dp(16), 0, dp(16), hudBottomInset) })
        photo.setOnTouchListener { _, event -> handleTouch(event) }
        loadPhoto(uri)
    }
    private fun dp(n: Int) = (n * resources.displayMetrics.density + 0.5f).toInt()
    private fun loadPhoto(target: Uri) {
        uri = target; photo.setImageDrawable(null); val request = ++loadId
        Thread { val bitmap = try { load(target) } catch (_: Exception) { null }; photo.post { if (active && request == loadId) { if (bitmap != null) { photo.setImageBitmap(bitmap); photo.post { if (active && request == loadId) fitPhoto() } } else Toast.makeText(context, "Could not open photo", Toast.LENGTH_SHORT).show() } } }.start()
    }
    private fun imageViewport(): RectF {
        val full = RectF(0f, 0f, photo.width.toFloat(), photo.height.toFloat())
        if (controlsVisible) {
            val topInset = topHeight.toFloat()
            val bottomInset = (hudHeight + hudBottomInset + mediaGap).toFloat()
            if (full.height() > topInset + bottomInset + dp(32)) {
                full.top += topInset
                full.bottom -= bottomInset
            }
        }
        return full
    }

    private fun fitPhoto() {
        val drawable = photo.drawable ?: return
        if (photo.width <= 0 || photo.height <= 0 || drawable.intrinsicWidth <= 0 || drawable.intrinsicHeight <= 0) return
        imageTransform.setRectToRect(RectF(0f, 0f, drawable.intrinsicWidth.toFloat(), drawable.intrinsicHeight.toFloat()), imageViewport(), Matrix.ScaleToFit.CENTER)
        zoom = 1f
        photo.imageMatrix = imageTransform
    }
    private fun constrainImage() {
        val drawable = photo.drawable ?: return
        val rect = RectF(0f, 0f, drawable.intrinsicWidth.toFloat(), drawable.intrinsicHeight.toFloat())
        imageTransform.mapRect(rect)
        if (zoom <= 1.001f) {
            fitPhoto()
            return
        }
        val viewport = imageViewport()
        val dx = if (rect.width() <= viewport.width()) viewport.centerX() - rect.centerX()
            else if (rect.left > viewport.left) viewport.left - rect.left
            else if (rect.right < viewport.right) viewport.right - rect.right else 0f
        val dy = if (rect.height() <= viewport.height()) viewport.centerY() - rect.centerY()
            else if (rect.top > viewport.top) viewport.top - rect.top
            else if (rect.bottom < viewport.bottom) viewport.bottom - rect.bottom else 0f
        imageTransform.postTranslate(dx, dy)
        photo.imageMatrix = imageTransform
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw || h != oldh) photo.post { if (active) fitPhoto() }
    }
    private fun handleTouch(event: MotionEvent): Boolean {
        pinch.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { animation?.cancel(); photo.animate().cancel(); downX = event.rawX; downY = event.rawY; previousX = event.rawX; previousY = event.rawY; gesture = 0; return true }
            MotionEvent.ACTION_POINTER_DOWN -> { gesture = 3; return true }
            MotionEvent.ACTION_MOVE -> {
                if (gesture == 3 || pinch.isInProgress) return true
                val dx = event.rawX - downX; val dy = event.rawY - downY
                if (zoom > 1.001f) {
                    if (maxOf(abs(dx), abs(dy)) > slop) gesture = 4
                    if (gesture == 4) { imageTransform.postTranslate(event.rawX - previousX, event.rawY - previousY); constrainImage() }
                    previousX = event.rawX; previousY = event.rawY
                    return true
                }
                if (gesture == 0 && maxOf(abs(dx), abs(dy)) > slop) gesture = if (abs(dx) > abs(dy)) 2 else if (dy > 0) 1 else 0
                if (gesture == 1) applyDrag(dy.coerceAtLeast(0f)) else if (gesture == 2) photo.translationX = dx
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (gesture == 1) animateVertical(if (event.actionMasked == MotionEvent.ACTION_UP && photo.translationY > height * 0.22f) height.toFloat() else 0f)
                else if (gesture == 2) {
                    val direction = if (photo.translationX < 0) 1 else -1
                    val target = if (event.actionMasked == MotionEvent.ACTION_UP && abs(photo.translationX) > width * 0.2f) neighbor(uri, direction) else null
                    if (target != null) { photo.translationX = 0f; loadPhoto(target) }
                    else { if (event.actionMasked == MotionEvent.ACTION_UP && abs(photo.translationX) > width * 0.2f) Toast.makeText(context, "No more loaded photos in this direction", Toast.LENGTH_SHORT).show(); photo.animate().translationX(0f).setDuration(180).start() }
                } else if (gesture == 0 && event.actionMasked == MotionEvent.ACTION_UP) {
                    controlsVisible = !controlsVisible
                    top.visibility = if (controlsVisible) View.VISIBLE else View.GONE
                    bottom.visibility = if (controlsVisible) View.VISIBLE else View.GONE
                    constrainImage()
                }
                gesture = 0; return true
            }
        }
        return true
    }
    private fun applyDrag(distance: Float) {
        val fraction = (distance / height.coerceAtLeast(1)).coerceIn(0f, 1f)
        photo.translationY = distance; val scale = 1f - 0.12f * fraction; photo.scaleX = scale; photo.scaleY = scale
        backdrop.alpha = (255 * (1f - fraction)).toInt(); top.alpha = 1f - fraction; bottom.alpha = 1f - fraction
    }
    private fun animateVertical(target: Float) {
        var cancelled = false
        animation = ValueAnimator.ofFloat(photo.translationY, target).apply {
            duration = 220; addUpdateListener { applyDrag(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() { override fun onAnimationCancel(animation: Animator) { cancelled = true }; override fun onAnimationEnd(animation: Animator) { if (!cancelled && target > 0 && active) close() } }); start()
        }
    }
    override fun onDetachedFromWindow() { active = false; loadId++; animation?.cancel(); super.onDetachedFromWindow() }
}
