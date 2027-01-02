package org.droidmatrix.droidgallery

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import kotlin.math.abs

enum class PhotoQuickAction(val label: String, val icon: Int, val minSdk: Int = 26) {
    BOARD("Move to board", R.drawable.ic_bookmark),
    SHARE("Share", R.drawable.ic_share_2),
    DETAILS("Details", R.drawable.ic_info),
    TRASH("Move to Trash", R.drawable.ic_trash, 30),
    SELECT("Select", R.drawable.ic_select)
}

fun sharePhoto(context: Context, uri: Uri) {
    val type = context.contentResolver.getType(uri) ?: "image/*"
    val intent = Intent(Intent.ACTION_SEND)
        .setType(type)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(intent, if (type.startsWith("video/")) "Share video" else "Share photo"))
}

fun showPhotoDetails(context: Context, uri: Uri) {
    var name = "Unknown"
    var size = "Unknown"
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                name = cursor.getString(0) ?: name
                if (!cursor.isNull(1)) size = android.text.format.Formatter.formatFileSize(context, cursor.getLong(1))
            }
        }
    }
    val title = if (context.contentResolver.getType(uri)?.startsWith("video/") == true) "Video details" else "Photo details"
    FancyDialog.show(context, title, "Name: $name\nSize: $size", actions = listOf("Close" to { it.dismiss() }))
}

class PhotoQuickActions private constructor(
    private val host: FrameLayout,
    private val image: ImageView,
    private val touchX: Float?,
    private val touchY: Float?,
    allowSelect: Boolean,
    private val onFinish: (PhotoQuickAction?) -> Unit
) : FrameLayout(host.context) {
    private val origin = IntArray(2)
    private val bounds = Rect()
    private val actions = PhotoQuickAction.entries.filter { Build.VERSION.SDK_INT >= it.minSdk && (allowSelect || it != PhotoQuickAction.SELECT) }
    private val scrim = View(context).apply { setBackgroundColor(0x99000000.toInt()); alpha = 0f }
    private val card = ImageView(context).apply {
        alpha = 0f
        scaleType = image.scaleType
        setImageDrawable(image.drawable?.constantState?.newDrawable(resources)?.mutate())
        background = rounded(0xffe8e8e8.toInt(), 14)
        clipToOutline = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val buttons = actions.map { action ->
        ImageView(context).apply {
            alpha = 0f
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = action.label
            isFocusable = true
            setImageResource(action.icon)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            setOnClickListener { finish(action) }
        }
    }
    private val label = TextView(context).apply {
        gravity = Gravity.CENTER
        textSize = 12f
        setTextColor(Color.WHITE)
        background = rounded(0xff181819.toInt(), 12)
        setPadding(dp(8), 0, dp(8), 0)
        visibility = INVISIBLE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private var selection = -1
    private var ending = false
    private var positioned = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    init {
        isClickable = true
        elevation = dp(24).toFloat()
        setOnClickListener { finish(null) }
        addView(scrim, LayoutParams(-1, -1))
        addView(card, at(0, 0, 0, 0))
        buttons.forEach { addView(it, at(dp(50), dp(50), 0, 0)) }
        addView(label, at(dp(112), dp(24), 0, 0))
        setSelectedAction(-1, animate = false)
        clipChildren = false
        addOnLayoutChangeListener(object : OnLayoutChangeListener {
            override fun onLayoutChange(view: View, left: Int, top: Int, right: Int, bottom: Int,
                oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int) {
                if (right <= left || bottom <= top) return
                removeOnLayoutChangeListener(this)
                post { if (!ending && isAttachedToWindow) position() }
            }
        })
    }

    private fun position() {
        val location = IntArray(2)
        image.getLocationOnScreen(location)
        getLocationOnScreen(origin)
        val fullWidth = image.width.coerceAtLeast(1)
        val fullHeight = image.height.coerceAtLeast(1)
        bounds.set(location[0] - origin[0], location[1] - origin[1],
            location[0] - origin[0] + fullWidth, location[1] - origin[1] + fullHeight)

        val edge = dp(12)
        val gap = dp(8)
        val available = width - edge * 2 - gap * (buttons.size - 1)
        val buttonSize = minOf(dp(50), (available / buttons.size).coerceAtLeast(1))
        val menuWidth = buttonSize * buttons.size + gap * (buttons.size - 1)
        val menuHeight = buttonSize + dp(32)
        val maxPhotoHeight = (height - menuHeight - edge * 3).coerceAtLeast(dp(48))
        val maxPhotoWidth = (width - edge * 2).coerceAtLeast(dp(48))
        val shrink = minOf(1f, maxPhotoWidth.toFloat() / fullWidth, maxPhotoHeight.toFloat() / fullHeight)
        val photoWidth = (fullWidth * shrink).toInt().coerceAtLeast(1)
        val photoHeight = (fullHeight * shrink).toInt().coerceAtLeast(1)
        val left = (bounds.centerX() - photoWidth / 2).coerceIn(edge, (width - edge - photoWidth).coerceAtLeast(edge))
        val below = bounds.bottom + edge + menuHeight <= height - edge
        val above = bounds.top - edge >= menuHeight + edge
        val preferBelow = below || (!above && bounds.centerY() < height / 2)
        val lowTop = if (preferBelow) edge else edge * 2 + menuHeight
        val highTop = if (preferBelow) height - edge * 3 - menuHeight - photoHeight else height - edge - photoHeight
        val top = (bounds.centerY() - photoHeight / 2).coerceIn(lowTop, highTop.coerceAtLeast(lowTop))
        val menuLeft = (left + photoWidth / 2 - menuWidth / 2).coerceIn(edge, (width - edge - menuWidth).coerceAtLeast(edge))
        val menuTop = if (preferBelow) top + photoHeight + edge else top - menuHeight - edge

        card.layoutParams = at(photoWidth, photoHeight, left, top)
        card.pivotX = (touchX?.minus(origin[0] + left) ?: photoWidth / 2f).coerceIn(0f, photoWidth.toFloat())
        card.pivotY = (touchY?.minus(origin[1] + top) ?: photoHeight / 2f).coerceIn(0f, photoHeight.toFloat())
        card.translationX = (bounds.centerX() - left - photoWidth / 2).toFloat()
        card.translationY = (bounds.centerY() - top - photoHeight / 2).toFloat()
        card.animate().alpha(1f).translationX(0f).translationY(0f).rotation(if (bounds.centerX() >= width / 2) -4f else 4f)
            .scaleX(1.035f).scaleY(1.035f).translationZ(dp(9).toFloat())
            .setDuration(170).setInterpolator(DecelerateInterpolator()).start()
        scrim.animate().alpha(1f).setDuration(160).start()
        buttons.forEachIndexed { i, button ->
            button.layoutParams = at(buttonSize, buttonSize, menuLeft + i * (buttonSize + gap), menuTop)
            button.translationY = dp(5).toFloat()
            button.animate().alpha(1f).translationY(0f).setStartDelay(12L * i).setDuration(125).start()
        }
        label.layoutParams = at(dp(112), dp(24), menuLeft, menuTop + buttonSize + dp(5))
        positioned = true
        if (touchX == null) buttons.first().requestFocus()
    }

    fun drag(rawX: Float, rawY: Float) {
        if (ending || !positioned || touchX == null || touchY == null) return
        val moved = abs(rawX - touchX) > slop || abs(rawY - touchY) > slop
        val x = rawX - origin[0]
        val y = rawY - origin[1]
        val next = if (!moved) -1 else buttons.indexOfFirst {
            it.width > 0 && x >= it.left - dp(3) && x < it.right + dp(3) &&
                y >= it.top - dp(4) && y < it.bottom + dp(4)
        }
        if (next != selection) {
            setSelectedAction(next, animate = true)
            if (next >= 0) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    fun release(rawX: Float, rawY: Float) {
        drag(rawX, rawY)
        finish(actions.getOrNull(selection))
    }

    private fun setSelectedAction(index: Int, animate: Boolean) {
        selection = index
        buttons.forEachIndexed { i, button ->
            val active = i == index
            button.background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(if (active) 0xfffaf7f3.toInt() else 0xf22c2b2a.toInt())
                setStroke(dp(1), if (active) 0xfffaf7f3.toInt() else 0x66faf7f3)
            }
            button.setColorFilter(if (active) 0xff181819.toInt() else Color.WHITE)
            button.isSelected = active
            if (animate) button.animate().setStartDelay(0).scaleX(if (active) 1.08f else 1f)
                .scaleY(if (active) 1.08f else 1f).translationY(if (active) -dp(3).toFloat() else 0f)
                .setDuration(100).start()
        }
        val button = buttons.getOrNull(index)
        label.visibility = if (button == null) INVISIBLE else VISIBLE
        if (button != null) {
            label.text = actions[index].label
            label.x = (button.left + button.width / 2f - dp(56)).coerceIn(dp(4).toFloat(), (width - dp(116)).coerceAtLeast(dp(4)).toFloat())
        }
    }

    fun finish(action: PhotoQuickAction?, animate: Boolean = true) {
        if (ending) return
        ending = true
        if (!animate || !positioned || action != null) {
            host.removeView(this)
            onFinish(action)
            return
        }
        buttons.forEach { it.animate().cancel(); it.visibility = INVISIBLE }
        label.visibility = INVISIBLE
        scrim.animate().alpha(0f).setDuration(150).start()
        val x = (bounds.centerX() - card.left - card.width / 2).toFloat()
        val y = (bounds.centerY() - card.top - card.height / 2).toFloat()
        card.animate().rotation(0f).scaleX(1f).scaleY(1f).translationX(x).translationY(y)
            .translationZ(0f).setDuration(160).withEndAction {
                host.removeView(this)
                onFinish(null)
            }.start()
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density + 0.5f).toInt()
    private fun at(w: Int, h: Int, x: Int, y: Int) = LayoutParams(w, h, Gravity.TOP or Gravity.LEFT).apply {
        leftMargin = x
        topMargin = y
    }
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    companion object {
        fun show(host: FrameLayout, image: ImageView, x: Float?, y: Float?, allowSelect: Boolean, finish: (PhotoQuickAction?) -> Unit): PhotoQuickActions? {
            if (image.drawable?.constantState == null || !image.isAttachedToWindow || host.width <= 0) return null
            val menu = PhotoQuickActions(host, image, x, y, allowSelect, finish)
            host.addView(menu, LayoutParams(-1, -1))
            return menu
        }
    }
}
