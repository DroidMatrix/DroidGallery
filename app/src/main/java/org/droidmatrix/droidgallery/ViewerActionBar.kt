package org.droidmatrix.droidgallery

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

class ViewerActionBar(
    context: Context,
    currentUri: () -> Uri,
    addToBoard: (Uri) -> Unit,
    moveToTrash: (Uri) -> Unit
) : LinearLayout(context) {
    init {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(6), 0, dp(6), 0)
        background = GradientDrawable().apply {
            setColor(0xee18181a.toInt())
            cornerRadius = dp(32).toFloat()
        }
        addAction("Share", R.drawable.ic_share_2) { sharePhoto(context, currentUri()) }
        addAction("Board", R.drawable.ic_bookmark) { addToBoard(currentUri()) }
        addAction("Details", R.drawable.ic_info) { showPhotoDetails(context, currentUri()) }
        addAction("Delete", R.drawable.ic_trash, Build.VERSION.SDK_INT >= 30) { moveToTrash(currentUri()) }
    }

    private fun addAction(label: String, iconId: Int, enabled: Boolean = true, click: () -> Unit) {
        val color = if (enabled) Color.WHITE else 0xff9b9b9b.toInt()
        val item = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            contentDescription = if (enabled) label else "$label, unavailable"
            isFocusable = enabled
            isEnabled = enabled
            if (enabled) setOnClickListener { click() }
        }
        item.addView(ImageView(context).apply {
            setImageResource(iconId)
            setColorFilter(color)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LayoutParams(dp(22), dp(22)))
        item.addView(TextView(context).apply {
            text = label
            textSize = 12f
            setTextColor(color)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LayoutParams(-1, -2).apply { topMargin = dp(3) })
        addView(item, LayoutParams(0, -1, 1f))
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
}
