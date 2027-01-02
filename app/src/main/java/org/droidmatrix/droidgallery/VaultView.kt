package org.droidmatrix.droidgallery

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

class VaultView(private val activity: Activity, private val closeSecurity: () -> Unit) : ScrollView(activity) {
    private enum class Page { SECURITY, LOCKED, SETUP, CHANGE, UNLOCKED }
    private enum class AutoLock(val label: String, val millis: Long) {
        IMMEDIATE("When I leave the app", 0), SHORT("After 30 seconds", 30_000), MINUTE("After 1 minute", 60_000)
    }

    private val preferences = activity.getSharedPreferences("vault_security", Context.MODE_PRIVATE)
    private val ink = 0xff181819.toInt()
    private val tint = 0xff6943e7.toInt()
    private val card = 0xffeee9e5.toInt()
    private val content = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(88))
    }
    private var page = Page.LOCKED
    private var firstPattern: ByteArray? = null
    private var authentication: CancellationSignal? = null
    private var unlocked = false
    private var backgroundAt: Long? = null
    private val configured get() = preferences.contains("patternTag")
    private val autoLock get() = AutoLock.entries[preferences.getInt("autoLock", 0).coerceIn(0, AutoLock.entries.lastIndex)]

    init {
        setBackgroundColor(0xfff9f6f4.toInt())
        addView(content, LayoutParams(-1, -2))
        render()
    }

    fun showSecurity() {
        cancelPrompt()
        discardPattern()
        page = Page.SECURITY
        render()
    }

    fun showVault() {
        page = if (unlocked) Page.UNLOCKED else Page.LOCKED
        render()
    }

    fun leave() {
        cancelPrompt()
        discardPattern()
        unlocked = false
    }

    fun backFromSecurity(): Boolean {
        if (page == Page.SECURITY) return false
        showSecurity()
        return true
    }

    fun background() {
        backgroundAt = SystemClock.elapsedRealtime()
        cancelPrompt()
        discardPattern()
        if (page == Page.SETUP || page == Page.CHANGE) page = Page.LOCKED
        if (autoLock == AutoLock.IMMEDIATE) lock()
    }

    fun foreground() {
        val since = backgroundAt ?: return
        backgroundAt = null
        if (SystemClock.elapsedRealtime() - since >= autoLock.millis) lock()
        else render()
    }

    private fun lock() {
        unlocked = false
        if (page == Page.UNLOCKED) page = Page.LOCKED
        render()
    }

    private fun discardPattern() {
        firstPattern?.fill(0)
        firstPattern = null
    }

    private fun cancelPrompt() {
        val active = authentication
        authentication = null
        active?.cancel()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()

    private fun rounded(color: Int, radius: Int = 18) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun label(value: String, size: Float, bold: Boolean = false) = TextView(activity).apply {
        text = value
        textSize = size
        setTextColor(ink)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun add(view: View, gap: Int = 10) {
        content.addView(view, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(gap) })
    }

    private fun button(title: String, primary: Boolean = false, action: () -> Unit) =
        label(title, 15f, true).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setTextColor(if (primary) Color.WHITE else ink)
            background = rounded(if (primary) ink else card, 24)
            setOnClickListener { action() }
        }

    private fun render(message: String? = null) {
        content.removeAllViews()
        when (page) {
            Page.SECURITY -> {
                add(label("‹  Vault security", 24f, true).apply {
                    minimumHeight = dp(48)
                    gravity = Gravity.CENTER_VERTICAL
                    contentDescription = "Back from Vault security"
                    setOnClickListener { closeSecurity() }
                }, 14)
                add(LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = rounded(card)
                    setPadding(dp(16), dp(16), dp(16), dp(16))
                    addView(label("Unlock method", 13f))
                    addView(label("Pattern + biometrics", 20f, true))
                    addView(label("1. Draw your Vault pattern\n2. Verify with Android biometrics", 14f).apply {
                        setPadding(0, dp(10), 0, 0)
                        setLineSpacing(dp(5).toFloat(), 1f)
                    })
                }, 12)
                add(button(if (configured) "Change pattern" else "Set up pattern") {
                    page = if (configured) Page.CHANGE else Page.SETUP
                    render()
                })
                add(button("Auto-lock · ${autoLock.label}") {
                    AlertDialog.Builder(activity).setTitle("Auto-lock")
                        .setSingleChoiceItems(AutoLock.entries.map { it.label }.toTypedArray(), autoLock.ordinal) { dialog, index ->
                            preferences.edit().putInt("autoLock", index).apply()
                            dialog.dismiss()
                            render()
                        }.setNegativeButton("Cancel", null).show()
                })
                add(button("Lock now", primary = true) { lock(); render("Vault locked") })
            }
            Page.UNLOCKED -> {
                add(label("Vault unlocked", 24f, true))
                add(label("No items in Vault", 16f))
                add(button("Lock now", primary = true, action = ::lock))
            }
            else -> renderPattern()
        }
        if (message != null) add(label(message, 14f).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        })
    }

    private fun renderPattern() {
        val setup = page == Page.SETUP || (!configured && page == Page.LOCKED)
        val title = when {
            setup -> "Set up Vault"
            page == Page.CHANGE -> "Change Vault pattern"
            else -> "Unlock Vault"
        }
        add(label(title, 24f, true))
        add(label("Pattern + biometrics", 15f))
        if (Build.VERSION.SDK_INT < 30) {
            add(label("Vault requires Android 11 or newer.", 15f))
            return
        }
        val manager = activity.getSystemService(BiometricManager::class.java)
        val available = manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        if (available == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED) {
            add(label("Set up a supported fingerprint or face in Android to continue.", 15f))
            add(button("Open Android biometric settings", true) {
                activity.startActivity(Intent(Settings.ACTION_BIOMETRIC_ENROLL)
                    .putExtra(Settings.EXTRA_BIOMETRIC_AUTHENTICATORS_ALLOWED, BiometricManager.Authenticators.BIOMETRIC_STRONG))
            })
            return
        }
        if (available != BiometricManager.BIOMETRIC_SUCCESS) {
            add(label("A strong Android biometric is currently unavailable.", 15f))
            return
        }
        val hint = when {
            firstPattern != null -> "Draw the same pattern again"
            setup -> "Draw a pattern using at least 4 dots"
            page == Page.CHANGE -> "Draw your current Vault pattern"
            else -> "Draw your Vault pattern"
        }
        add(label(hint, 15f, true))
        add(PatternPad(activity, tint, ::onPattern).apply { background = rounded(Color.WHITE) })
        add(label("Android biometrics comes next", 14f))
        if (page == Page.SETUP || page == Page.CHANGE) add(button("Cancel", action = ::showSecurity))
    }

    private fun onPattern(pattern: ByteArray) {
        try {
            if (authentication != null) return
            val setup = page == Page.SETUP || !configured
            if (setup) {
                if (pattern.size < 4) {
                    render("Connect at least 4 dots.")
                    return
                }
                val first = firstPattern
                if (first == null) {
                    firstPattern = pattern.copyOf()
                    render()
                    return
                }
                if (!MessageDigest.isEqual(first, pattern)) {
                    discardPattern()
                    render("Patterns didn’t match. Draw a new pattern.")
                    return
                }
                val tag = tagPattern(pattern, createKey = !configured)
                discardPattern()
                verifyBiometric {
                    if (preferences.edit().putString("patternTag", Base64.encodeToString(tag, Base64.NO_WRAP))
                            .remove("failures").remove("retryAfter").commit()) {
                        unlocked = true
                        page = Page.UNLOCKED
                        render()
                    } else render("Couldn’t save the Vault pattern.")
                }
                return
            }

            val now = System.currentTimeMillis()
            if (now < preferences.getLong("retryAfter", 0)) {
                render("Too many attempts. Wait 30 seconds and try again.")
                return
            }
            val stored = Base64.decode(checkNotNull(preferences.getString("patternTag", null)), Base64.NO_WRAP)
            if (!MessageDigest.isEqual(stored, tagPattern(pattern, createKey = false))) {
                val failures = preferences.getInt("failures", 0) + 1
                preferences.edit().putInt("failures", if (failures >= 5) 0 else failures)
                    .putLong("retryAfter", if (failures >= 5) now + 30_000 else 0).commit()
                render(if (failures >= 5) "Too many attempts. Wait 30 seconds and try again." else "Pattern didn’t match.")
                return
            }
            preferences.edit().remove("failures").remove("retryAfter").apply()
            val changing = page == Page.CHANGE
            verifyBiometric {
                if (changing) page = Page.SETUP
                else {
                    unlocked = true
                    page = Page.UNLOCKED
                }
                render()
            }
        } catch (_: Exception) {
            discardPattern()
            render("Couldn’t verify the Vault pattern.")
        } finally {
            pattern.fill(0)
        }
    }

    private fun tagPattern(pattern: ByteArray, createKey: Boolean): ByteArray {
        val alias = "DroidGallery.Vault.Pattern"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key = store.getKey(alias, null) as? SecretKey ?: run {
            check(createKey)
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN).build())
            }.generateKey()
        }
        return Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal(pattern)
    }

    private fun verifyBiometric(success: () -> Unit) {
        if (Build.VERSION.SDK_INT < 30) return
        val signal = CancellationSignal()
        authentication = signal
        try {
            BiometricPrompt.Builder(activity)
                .setTitle("Verify for Vault")
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .setNegativeButton("Cancel", activity.mainExecutor) { _, _ ->
                    if (authentication === signal) {
                        cancelPrompt()
                        render("Biometric verification canceled.")
                    }
                }.build().authenticate(signal, activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (authentication !== signal) return
                        authentication = null
                        success()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (authentication !== signal) return
                        authentication = null
                        render(errString.toString())
                    }
                })
        } catch (error: Exception) {
            cancelPrompt()
            throw error
        }
    }

    private class PatternPad(context: Context, private val accent: Int, private val complete: (ByteArray) -> Unit) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val points = mutableListOf<Int>()
        private var dragging = false
        private var fingerX = 0f
        private var fingerY = 0f

        init { contentDescription = "Vault pattern grid"; isFocusable = true }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            setMeasuredDimension(width, minOf(width, (240 * resources.displayMetrics.density).toInt()))
        }

        private fun step() = minOf(width, height) / 4f
        private fun x(index: Int) = width / 2f + (index % 3 - 1) * step()
        private fun y(index: Int) = height / 2f + (index / 3 - 1) * step()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            paint.color = accent
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = 4 * resources.displayMetrics.density
            points.zipWithNext().forEach { (a, b) -> canvas.drawLine(x(a), y(a), x(b), y(b), paint) }
            if (dragging) points.lastOrNull()?.let { canvas.drawLine(x(it), y(it), fingerX, fingerY, paint) }
            for (index in 0..8) {
                paint.color = if (index in points) accent else 0xff96919d.toInt()
                canvas.drawCircle(x(index), y(index), 6 * resources.displayMetrics.density, paint)
            }
        }

        private fun sample(x: Float, y: Float) {
            fingerX = x
            fingerY = y
            val hit = (0..8).firstOrNull { kotlin.math.hypot(x - x(it), y - y(it)) < step() * .30f } ?: return
            if (hit in points) return
            points.lastOrNull()?.let { last ->
                val rowSum = last / 3 + hit / 3
                val columnSum = last % 3 + hit % 3
                if (rowSum % 2 == 0 && columnSum % 2 == 0) {
                    val middle = rowSum / 2 * 3 + columnSum / 2
                    if (middle !in points) points.add(middle)
                }
            }
            points.add(hit)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent.requestDisallowInterceptTouchEvent(true)
                    points.clear()
                    dragging = true
                    sample(event.x, event.y)
                }
                MotionEvent.ACTION_MOVE -> if (dragging) {
                    for (index in 0 until event.historySize) sample(event.getHistoricalX(index), event.getHistoricalY(index))
                    sample(event.x, event.y)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                    if (dragging && event.actionMasked == MotionEvent.ACTION_UP) {
                        sample(event.x, event.y)
                        if (points.isNotEmpty()) complete(ByteArray(points.size) { points[it].toByte() })
                    }
                    dragging = false
                    points.clear()
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            invalidate()
            return true
        }
    }
}
