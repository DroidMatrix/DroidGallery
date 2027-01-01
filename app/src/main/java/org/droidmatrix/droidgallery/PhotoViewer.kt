package org.droidmatrix.droidgallery

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

class PhotoViewer(context: Context, private val uri: Uri, load: () -> Bitmap?, private val close: () -> Unit) : FrameLayout(context) {
    private val backdrop = ColorDrawable(Color.BLACK)
    private val photo = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER; contentDescription = "Photo" }
    private val controls = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(0x99000000.toInt()) }
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var controlsVisible = true
    private var active = true
    init {
        background = backdrop
        isClickable = true
        addView(photo, LayoutParams(-1, -1))
        val back = TextView(context).apply { text = "‹"; textSize = 32f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; contentDescription = "Back"; setOnClickListener { close() } }
        val spacer = View(context)
        val share = TextView(context).apply { text = "Share"; textSize = 16f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; setOnClickListener {
            val send = Intent(Intent.ACTION_SEND).setType(context.contentResolver.getType(uri) ?: "image/*").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(Intent.createChooser(send, "Share photo"))
        } }
        controls.addView(back, LinearLayout.LayoutParams(dp(56), dp(56)))
        controls.addView(spacer, LinearLayout.LayoutParams(0, dp(56), 1f))
        controls.addView(share, LinearLayout.LayoutParams(dp(80), dp(56)))
        addView(controls, LayoutParams(-1, dp(56), Gravity.TOP))
        photo.setOnTouchListener { _, event -> handleTouch(event) }
        Thread { val bitmap = try { load() } catch (_: Exception) { null }; photo.post { if (active) { if (bitmap != null) photo.setImageBitmap(bitmap) else android.widget.Toast.makeText(context, "Could not open photo", android.widget.Toast.LENGTH_SHORT).show() } } }.start()
    }
    private fun dp(n: Int) = (n * resources.displayMetrics.density + 0.5f).toInt()
    private fun handleTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = event.rawX; downY = event.rawY; dragging = false; photo.animate().cancel(); return true }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downX; val dy = event.rawY - downY
                if (!dragging && dy > slop && dy > abs(dx)) dragging = true
                if (dragging) applyDrag(dy.coerceAtLeast(0f))
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    if (event.actionMasked == MotionEvent.ACTION_UP && photo.translationY > height * 0.22f) animateTo(height.toFloat(), true)
                    else animateTo(0f, false)
                } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                    controlsVisible = !controlsVisible; controls.visibility = if (controlsVisible) View.VISIBLE else View.GONE
                }
                dragging = false; return true
            }
        }
        return true
    }
    private fun applyDrag(distance: Float) {
        val fraction = (distance / height.coerceAtLeast(1)).coerceIn(0f, 1f)
        photo.translationY = distance
        val scale = 1f - 0.12f * fraction
        photo.scaleX = scale; photo.scaleY = scale
        backdrop.alpha = (255 * (1f - fraction)).toInt()
        controls.alpha = 1f - fraction
    }
    private fun animateTo(target: Float, dismiss: Boolean) {
        ValueAnimator.ofFloat(photo.translationY, target).apply {
            duration = 220
            addUpdateListener { applyDrag(it.animatedValue as Float) }
            addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(animation: android.animation.Animator) { if (dismiss && active) close() } })
            start()
        }
    }
    override fun onDetachedFromWindow() { active = false; super.onDetachedFromWindow() }
}
