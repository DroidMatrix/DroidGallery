package org.droidmatrix.droidgallery

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.transition.ChangeBounds
import android.transition.Fade
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

class BottomBar(context: Context, private val onSelect: (Int) -> Unit) : LinearLayout(context) {
    private val names = listOf("Home", "Boards", "Vault", "Settings")
    private val icons = listOf(R.drawable.ic_house, R.drawable.ic_panels_top_left, R.drawable.ic_archive, R.drawable.ic_settings)
    private val items = mutableListOf<LinearLayout>()
    private val images = mutableListOf<ImageView>()
    private val labels = mutableListOf<TextView>()
    private val density = resources.displayMetrics.density
    private fun dp(value: Int) = (value * density + 0.5f).toInt()
    private fun pill(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(30).toFloat() }
    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(6), dp(6), dp(6), dp(6))
        background = pill(Color.rgb(24, 24, 25))
        elevation = dp(6).toFloat()
        names.forEachIndexed { index, name ->
            val item = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER
                contentDescription = name
                isFocusable = true
                setOnClickListener { select(index); onSelect(index) }
            }
            val image = ImageView(context).apply { setImageResource(icons[index]); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
            val label = TextView(context).apply {
                text = name; textSize = 13f; setTextColor(Color.WHITE)
                maxLines = 1; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            item.addView(image, LayoutParams(dp(22), dp(22)))
            item.addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(7) })
            items.add(item); images.add(image); labels.add(label)
            addView(item, LayoutParams(0, dp(48), 1f))
        }
        select(0, false)
    }
    fun select(index: Int, animate: Boolean = true) {
        if (animate) TransitionManager.beginDelayedTransition(this, TransitionSet().addTransition(ChangeBounds()).addTransition(Fade()).setDuration(220))
        items.forEachIndexed { i, item ->
            val active = i == index
            item.isSelected = active
            item.background = pill(if (active) Color.rgb(57, 57, 59) else Color.TRANSPARENT)
            images[i].setColorFilter(if (active) Color.WHITE else Color.rgb(190, 190, 190))
            labels[i].visibility = if (active) View.VISIBLE else View.GONE
            item.layoutParams = (item.layoutParams as LayoutParams).apply { weight = if (active) 1.8f else 1f }
        }
    }
}
