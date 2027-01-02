package org.droidmatrix.droidgallery

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class GallerySettingsView(
    context: Context,
    manageMedia: () -> Unit,
    connectBoards: () -> Unit,
    manageInstalls: () -> Unit,
    manageMediaOperations: () -> Unit,
    openTrash: () -> Unit,
    openVaultSecurity: () -> Unit
) : ScrollView(context) {
    private val ink = 0xff181819.toInt()
    private val muted = 0xff514c48.toInt()
    private val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
    private fun surface(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private data class PermissionRow(val detail: TextView, val action: Button)

    private val permissions = card("Permissions")
    private val media = permissionRow(R.drawable.ic_image, "Photos and videos", manageMedia)
    private val storage = permissionRow(R.drawable.ic_folder, "Board storage", connectBoards)
    private val installs = permissionRow(R.drawable.ic_download, "Install updates", manageInstalls)
    private val mediaOperations = if (android.os.Build.VERSION.SDK_INT >= 31) {
        permissionRow(R.drawable.ic_settings, "Media management", manageMediaOperations)
    } else null
    private val updates = card("App updates")
    val updateStatus = label(false).apply {
        visibility = View.GONE
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    val updateButton = actionButton("Check for updates", true)

    private val trashCount = label(false)
    private val trashRow = row(R.drawable.ic_trash, "Trash").let { (view, _) ->
        view.apply {
            minimumHeight = dp(52)
            contentDescription = "Open Trash"
            background = surface(0xfff0ebe7.toInt(), 18)
            addView(trashCount)
            addView(label(true).apply { text = "›"; setPadding(dp(10), 0, dp(4), 0) })
            setOnClickListener { openTrash() }
        }
    }

    fun setTrashCount(count: Int?) {
        trashCount.text = when (count) {
            null -> ""
            1 -> "1 item"
            else -> "$count items"
        }
    }

    init {
        setPadding(dp(14), dp(14), dp(14), dp(88))
        addView(content, LayoutParams(-1, -2))

        val version = row(R.drawable.ic_info, "App version")
        version.second.addView(label(false).apply { text = BuildConfig.VERSION_NAME })
        updates.addView(version.first)
        divider(updates)
        updates.addView(updateStatus, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(14), dp(10), dp(14), 0)
        })
        updates.addView(updateButton, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(14), dp(12), dp(14), dp(14))
        })
        if (android.os.Build.VERSION.SDK_INT >= 30) content.addView(trashRow)
        val security = row(R.drawable.ic_archive, "Vault security").first.apply {
            minimumHeight = dp(52)
            background = surface(0xfff0ebe7.toInt(), 18)
            addView(label(true).apply { text = "›" })
            setOnClickListener { openVaultSecurity() }
        }
        content.addView(security, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

    }

    fun showPermissions(mediaAccess: String, connected: Boolean, canInstall: Boolean) {
        media.detail.text = mediaAccess
        storage.detail.text = if (connected) "Connected to DCIM" else "Allow access to DCIM"
        storage.action.text = if (connected) "Manage" else "Connect"
        styleButton(storage.action, !connected)
        installs.detail.text = if (canInstall) "Allowed from DroidGallery" else "Allow APK updates"
        installs.action.text = if (canInstall) "Manage" else "Allow"
    }

    fun showMediaManagement(allowed: Boolean, boardMoves: Boolean) {
        val item = mediaOperations ?: return
        item.detail.text = when {
            boardMoves -> "DroidGallery confirms moves and deletes"
            allowed -> "Enabled for Trash"
            else -> "Optional"
        }
        item.action.text = if (allowed) "Manage" else "Enable"
    }

    private fun card(title: String) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        clipToOutline = true
        background = surface(0xfff0ebe7.toInt(), 18)
        addView(label(true).apply {
            text = title
            textSize = 17f
            setPadding(dp(16), dp(13), dp(16), dp(13))
            setBackgroundColor(0xffe8e2de.toInt())
            androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
        })
        content.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
    }

    private fun label(strong: Boolean) = TextView(context).apply {
        textSize = if (strong) 15f else 13f
        setTextColor(if (strong) ink else muted)
        if (strong) setTypeface(null, Typeface.BOLD)
    }

    private fun row(icon: Int, title: String): Pair<LinearLayout, LinearLayout> {
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(10), dp(8))
        }
        row.addView(ImageView(context).apply {
            setImageResource(icon)
            setColorFilter(ink)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(22), dp(22)))
        val labels = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(true).apply { text = title })
        }
        row.addView(labels, LinearLayout.LayoutParams(0, -2, 1f).apply {
            marginStart = dp(12)
            marginEnd = dp(8)
        })
        return row to labels
    }

    private fun permissionRow(icon: Int, title: String, onClick: () -> Unit): PermissionRow {
        if (permissions.childCount > 1) divider(permissions)
        val (row, labels) = row(icon, title)
        val detail = label(false)
        labels.addView(detail)
        val action = actionButton("Manage").apply {
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.contentDescription = "$text $title"
                }
            }
            setOnClickListener { onClick() }
        }
        row.addView(action, LinearLayout.LayoutParams(-2, -2))
        permissions.addView(row)
        return PermissionRow(detail, action)
    }

    private fun divider(card: LinearLayout) {
        card.addView(View(context).apply { setBackgroundColor(0xffd9d2cd.toInt()) },
            LinearLayout.LayoutParams(-1, dp(1)).apply { setMargins(dp(14), 0, dp(14), 0) })
    }

    private fun actionButton(title: String, primary: Boolean = false) = Button(context).apply {
        text = title
        isAllCaps = false
        minimumHeight = dp(48)
        minWidth = 0
        minimumWidth = 0
        textSize = 13f
        elevation = 0f
        stateListAnimator = null
        setPadding(dp(12), dp(8), dp(12), dp(8))
        styleButton(this, primary)
    }

    private fun styleButton(button: Button, primary: Boolean) {
        button.setTextColor(if (primary) Color.WHITE else ink)
        button.backgroundTintList = null
        button.background = RippleDrawable(ColorStateList.valueOf(0x33888888),
            surface(if (primary) ink else 0xffe4ded9.toInt(), 24), null)
    }
}
