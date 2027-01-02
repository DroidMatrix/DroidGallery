package org.droidmatrix.droidgallery

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

object FancyDialog {
    fun show(context: Context, title: String, message: String? = null, input: EditText? = null, actions: List<Pair<String, (AlertDialog) -> Unit>>) {
        fun dp(n: Int) = (n * context.resources.displayMetrics.density + 0.5f).toInt()
        fun shape(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
        val panel = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(24), dp(24), dp(16)); background = shape(0xfffffaf7.toInt(), 28) }
        panel.addView(TextView(context).apply { text = title; textSize = 21f; setTextColor(Color.BLACK); gravity = Gravity.CENTER; setTypeface(null, Typeface.BOLD) }, LinearLayout.LayoutParams(-1, -2))
        if (message != null) panel.addView(TextView(context).apply { text = message; textSize = 15f; setTextColor(Color.DKGRAY); gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        if (input != null) { input.setPadding(dp(16), 0, dp(16), 0); input.background = shape(0xfff0edeb.toInt(), 14); panel.addView(input, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(18) }) }
        val scroll = android.widget.ScrollView(context).apply { addView(panel); isFillViewport = false; background = shape(0xfffffaf7.toInt(), 28); clipToOutline = true }
        val dialog = AlertDialog.Builder(context).setView(scroll).create()
        actions.forEachIndexed { index, action ->
            val button = TextView(context).apply { text = action.first; textSize = 16f; gravity = Gravity.CENTER; setTextColor(if (index == 0) Color.WHITE else Color.DKGRAY); if (index == 0) background = shape(Color.BLACK, 25); setOnClickListener { action.second(dialog) } }
            panel.addView(button, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(if (index == 0) 18 else 2) })
        }
        dialog.show(); dialog.window?.setBackgroundDrawableResource(android.R.color.transparent); dialog.window?.setLayout(context.resources.displayMetrics.widthPixels - dp(64), -2)
    }
}
