package org.droidmatrix.droidgallery

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.transition.ChangeBounds
import android.transition.TransitionManager
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

class BottomBar(context: Context, private val onSelect: (Int) -> Unit) : LinearLayout(context) {
    private val names = listOf("Home", "Boards", "Search", "Settings")
    private val icons = listOf(R.drawable.ic_house, R.drawable.ic_panels_top_left, R.drawable.ic_search, R.drawable.ic_settings)
    private val items = mutableListOf<TextView>()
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
            val item = TextView(context).apply {
                gravity = Gravity.CENTER
                textSize = 13f
                setTextColor(Color.WHITE)
                contentDescription = name
                compoundDrawablePadding = dp(6)
                setOnClickListener { select(index); onSelect(index) }
                isFocusable = true
            }
            items.add(item)
            addView(item, LayoutParams(0, dp(48), 1f))
        }
        select(0, false)
    }
    fun select(index: Int, animate: Boolean = true) {
        if (animate) TransitionManager.beginDelayedTransition(this, ChangeBounds().setDuration(220))
        items.forEachIndexed { i, item ->
            val active = i == index
            item.text = if (active) names[i] else ""
            item.isSelected = active
            item.background = pill(if (active) Color.rgb(57, 57, 59) else Color.TRANSPARENT)
            val icon = context.getDrawable(icons[i])!!.mutate()
            icon.setTint(if (active) Color.WHITE else Color.rgb(190, 190, 190))
            icon.setBounds(0, 0, dp(22), dp(22))
            item.setCompoundDrawables(icon, null, null, null)
            item.layoutParams = (item.layoutParams as LayoutParams).apply { weight = if (active) 1.8f else 1f }
        }
    }
}
