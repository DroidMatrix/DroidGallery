package org.droidmatrix.droidgallery

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import java.util.Locale
import java.util.concurrent.Executors

class VideoViewer(
    context: Context,
    val uri: Uri,
    initialPosition: Int,
    autoPlay: Boolean,
    addToBoard: (Uri) -> Unit,
    moveToTrash: (Uri) -> Unit,
    private val setFullScreen: (Boolean) -> Unit,
    close: () -> Unit
) : FrameLayout(context), TextureView.SurfaceTextureListener {
    private val texture = TextureView(context)
    private val videoArea = FrameLayout(context)
    private val controls = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val playback = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val filmstrip = LinearLayout(context).apply { background = shape(0xff312f2e.toInt(), 8); clipToOutline = true }
    private val timeline = SeekBar(context).apply {
        max = 1000
        contentDescription = "Video timeline"
        isEnabled = false
        progressTintList = ColorStateList.valueOf(Color.WHITE)
        progressBackgroundTintList = ColorStateList.valueOf(0x66ffffff)
        thumbTintList = ColorStateList.valueOf(Color.WHITE)
    }
    private val elapsed = timestamp()
    private val duration = timestamp()
    private val message = TextView(context).apply {
        text = "Loading video…"
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setPadding(dp(12), 0, dp(12), 0)
    }
    private val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val play = icon(R.drawable.ic_play, "Play") { togglePlayback() }
    private val backTen = skipButton("−10", "Back 10 seconds", -10000)
    private val forwardTen = skipButton("+10", "Forward 10 seconds", 10000)
    private val handler = Handler(Looper.getMainLooper())
    private val thumbnails = Executors.newSingleThreadExecutor()
    private var requestedFrames = false
    private val audio = context.getSystemService(AudioManager::class.java)
    private val audioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
        .build()
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(audioAttributes)
        .setOnAudioFocusChangeListener({ change -> if (change < 0) pausePlayback() }, handler)
        .build()
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var ready = false
    private var closed = false
    private var seeking = false
    private var wantsPlay = autoPlay
    private var ended = false
    private var muted = false
    private var rate = 1f
    private var fullScreen = false
    private var controlsVisible = true
    private var lastPosition = initialPosition
    private var totalMs = 0
    private var videoWidth = 0
    private var videoHeight = 0

    private val ticker = object : Runnable {
        override fun run() {
            if (closed) return
            if (!seeking && ready) updateTime(positionMs())
            handler.postDelayed(this, 250)
        }
    }

    init {
        setBackgroundColor(Color.BLACK)
        isClickable = true
        texture.surfaceTextureListener = this
        texture.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        videoArea.contentDescription = "Video"
        videoArea.setOnClickListener { showControls(!controlsVisible) }
        videoArea.addView(texture, LayoutParams(-1, -1, Gravity.CENTER))
        videoArea.addView(message, LayoutParams(-1, -1))
        videoArea.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitVideo() }
        addView(videoArea, LayoutParams(-1, -1))

        header.addView(icon(R.drawable.ic_arrow_left, "Back", close), LinearLayout.LayoutParams(dp(48), dp(48)))
        header.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        header.addView(icon(R.drawable.ic_ellipsis, "Playback options", ::showOptions), LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(header, LayoutParams(-1, dp(54), Gravity.TOP).apply { setMargins(dp(10), 0, dp(10), 0) })

        val transport = LinearLayout(context).apply { gravity = Gravity.CENTER }
        transport.addView(backTen, LinearLayout.LayoutParams(dp(54), dp(44)))
        transport.addView(play, LinearLayout.LayoutParams(dp(56), dp(50)).apply {
            leftMargin = dp(10); rightMargin = dp(10)
        })
        transport.addView(forwardTen, LinearLayout.LayoutParams(dp(54), dp(44)))
        playback.addView(transport)
        val timelineRow = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        timelineRow.addView(elapsed, LinearLayout.LayoutParams(dp(52), -2))
        val track = FrameLayout(context)
        track.addView(filmstrip, LayoutParams(-1, dp(20), Gravity.CENTER).apply { setMargins(dp(8), 0, dp(8), 0) })
        track.addView(timeline, LayoutParams(-1, -1))
        timelineRow.addView(track, LinearLayout.LayoutParams(0, dp(44), 1f))
        timelineRow.addView(duration, LinearLayout.LayoutParams(dp(52), -2))
        playback.addView(timelineRow)
        controls.addView(playback, LinearLayout.LayoutParams(-1, -2))
        controls.addView(ViewerActionBar(context, { uri }, {
            pausePlayback()
            addToBoard(it)
        }, {
            pausePlayback()
            moveToTrash(it)
        }), LinearLayout.LayoutParams(-1, dp(60)).apply { topMargin = dp(4) })
        addView(controls, LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            setMargins(dp(16), 0, dp(16), dp(16))
        })
        timeline.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(view: SeekBar) { seeking = true }
            override fun onProgressChanged(view: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val target = (totalMs.toLong() * progress / view.max).toInt()
                    elapsed.text = formatTime(target)
                    if (!seeking) seekTo(target)
                }
            }
            override fun onStopTrackingTouch(view: SeekBar) {
                if (totalMs > 0) seekTo((totalMs.toLong() * view.progress / view.max).toInt())
                seeking = false
            }
        })
        renderTransport()
        showControls(true)
        handler.post(ticker)
    }

    fun positionMs(): Int = if (ready) runCatching { player?.currentPosition ?: lastPosition }.getOrDefault(lastPosition)
        else lastPosition

    fun pausePlayback() {
        wantsPlay = false
        if (ready) player?.let { if (it.isPlaying) it.pause() }
        audio.abandonAudioFocusRequest(focusRequest)
        renderTransport()
    }

    private fun startPlayback() {
        val current = player ?: return
        if (!ready) return
        if (!muted && audio.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            wantsPlay = false
            renderTransport()
            return
        }
        if (ended) seekTo(0)
        wantsPlay = true
        runCatching {
            current.start()
            current.playbackParams = PlaybackParams().allowDefaults().setSpeed(rate)
        }.onFailure {
            runCatching { current.pause() }
            wantsPlay = false
            audio.abandonAudioFocusRequest(focusRequest)
            message.text = "Could not play this video."
        }
        message.visibility = if (wantsPlay) GONE else VISIBLE
        renderTransport()
    }

    private fun togglePlayback() {
        if (player?.isPlaying == true) pausePlayback() else startPlayback()
    }

    private fun seekTo(ms: Int) {
        if (!ready) return
        lastPosition = ms.coerceIn(0, totalMs)
        ended = lastPosition >= totalMs
        player?.seekTo(lastPosition.toLong(), MediaPlayer.SEEK_CLOSEST)
        updateTime(lastPosition)
    }

    private fun renderTransport() {
        val playing = ready && player?.isPlaying == true
        play.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        play.contentDescription = if (playing) "Pause" else "Play"
        listOf(play, backTen, forwardTen, timeline).forEach { it.isEnabled = ready }
    }

    private fun updateTime(position: Int) {
        val currentText = formatTime(position)
        val totalText = formatTime(totalMs)
        if (elapsed.text != currentText) elapsed.text = currentText
        if (duration.text != totalText) duration.text = totalText
        if (totalMs > 0) timeline.progress = (position.toLong() * timeline.max / totalMs).toInt()
    }

    private fun showControls(show: Boolean) {
        controlsVisible = show
        header.visibility = if (show) VISIBLE else GONE
        controls.visibility = if (show) VISIBLE else GONE
        val gap = dp(8)
        videoArea.layoutParams = LayoutParams(-1, -1).apply {
            topMargin = if (show) dp(54) + gap else 0
            bottomMargin = if (show) dp(50 + 44 + 4 + 60 + 16) + gap else 0
        }
        videoArea.contentDescription = if (show) "Video, hide controls" else "Video, show controls"
    }

    private fun fitVideo() {
        if (videoWidth <= 0 || videoHeight <= 0 || videoArea.width <= 0 || videoArea.height <= 0) return
        val scale = minOf(videoArea.width.toFloat() / videoWidth, videoArea.height.toFloat() / videoHeight)
        val w = (videoWidth * scale).toInt().coerceAtLeast(1)
        val h = (videoHeight * scale).toInt().coerceAtLeast(1)
        if (texture.layoutParams.width != w || texture.layoutParams.height != h) {
            texture.layoutParams = LayoutParams(w, h, Gravity.CENTER)
        }
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        if (closed) return
        val output = Surface(texture)
        surface = output
        val current = MediaPlayer()
        player = current
        try {
            current.setAudioAttributes(audioAttributes)
            current.setSurface(output)
            current.setDataSource(context, uri)
            current.setOnVideoSizeChangedListener { _, w, h -> videoWidth = w; videoHeight = h; fitVideo() }
            current.setOnPreparedListener {
                if (closed || player !== it) return@setOnPreparedListener
                ready = true
                totalMs = it.duration.coerceAtLeast(0)
                it.setVolume(if (muted) 0f else 1f, if (muted) 0f else 1f)
                message.visibility = GONE
                val resumePosition = lastPosition
                seekTo(resumePosition)
                if (wantsPlay) startPlayback()
                renderTransport()
                loadFilmstrip()
            }
            current.setOnCompletionListener {
                ended = true
                wantsPlay = false
                audio.abandonAudioFocusRequest(focusRequest)
                updateTime(totalMs)
                renderTransport()
            }
            current.setOnErrorListener { _, _, _ -> failPlayback(); true }
            current.prepareAsync()
        } catch (_: Exception) {
            failPlayback()
        }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        lastPosition = positionMs()
        releasePlayer()
        return true
    }

    private fun failPlayback() {
        wantsPlay = false
        releasePlayer()
        message.text = "Could not play this video."
        message.visibility = VISIBLE
        renderTransport()
    }

    private fun releasePlayer() {
        ready = false
        player?.release()
        player = null
        surface?.release()
        surface = null
        audio.abandonAudioFocusRequest(focusRequest)
    }

    private fun loadFilmstrip() {
        if (Build.VERSION.SDK_INT < 27 || totalMs <= 0 || requestedFrames) return
        requestedFrames = true
        val length = totalMs.toLong()
        thumbnails.execute {
            val frames = runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    (0 until 7).mapNotNull { index ->
                        if (Thread.currentThread().isInterrupted) null else runCatching {
                            retriever.getScaledFrameAtTime(length * 1000 / 7 * index,
                                MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 96, 64)
                        }.getOrNull()
                    }
                } finally {
                    retriever.release()
                }
            }.getOrDefault(emptyList<Bitmap>())
            post {
                if (closed) return@post
                frames.forEach { frame ->
                    filmstrip.addView(ImageView(context).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        setImageBitmap(frame)
                        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LinearLayout.LayoutParams(0, -1, 1f))
                }
            }
        }
    }

    private fun showOptions() {
        FancyDialog.show(context, "Playback options", actions = listOf(
            (if (muted) "Unmute" else "Mute") to { dialog ->
                dialog.dismiss()
                muted = !muted
                val volume = if (muted) 0f else 1f
                if (ready) player?.setVolume(volume, volume)
                if (muted) audio.abandonAudioFocusRequest(focusRequest)
                else if (player?.isPlaying == true && audio.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                    pausePlayback()
                }
            },
            "Playback speed" to { dialog -> dialog.dismiss(); showSpeed() },
            (if (fullScreen) "Exit full screen" else "Full screen") to { dialog ->
                dialog.dismiss()
                fullScreen = !fullScreen
                setFullScreen(fullScreen)
                showControls(!fullScreen)
            },
            "Cancel" to { it.dismiss() }
        ))
    }

    private fun showSpeed() {
        val options = listOf(0.5f, 1f, 1.5f, 2f).map { speed ->
            "${speed}×" to { dialog: android.app.AlertDialog ->
                dialog.dismiss()
                rate = speed
                if (ready && player?.isPlaying == true) startPlayback()
            }
        }
        FancyDialog.show(context, "Playback speed", actions = options + ("Cancel" to { it.dismiss() }))
    }

    private fun shape(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }
    private fun icon(resource: Int, label: String, click: () -> Unit) = ImageView(context).apply {
        setImageResource(resource)
        contentDescription = label
        isFocusable = true
        setPadding(dp(12), dp(12), dp(12), dp(12))
        background = shape(0xff1f1e1d.toInt(), 24)
        setOnClickListener { click() }
    }
    private fun skipButton(text: String, label: String, offset: Int) = TextView(context).apply {
        this.text = text
        textSize = 15f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        isFocusable = true
        contentDescription = label
        background = shape(0xff1f1e1d.toInt(), 22)
        setOnClickListener { seekTo(positionMs() + offset) }
    }
    private fun timestamp() = TextView(context).apply {
        text = "0:00"
        setTextColor(Color.WHITE)
        textSize = 12f
        gravity = Gravity.CENTER
    }
    private fun formatTime(ms: Int): String {
        val seconds = ms / 1000
        return if (seconds < 3600) String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
        else String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    }
    private fun dp(n: Int) = (resources.displayMetrics.density * n + .5f).toInt()

    override fun onDetachedFromWindow() {
        closed = true
        handler.removeCallbacks(ticker)
        thumbnails.shutdownNow()
        releasePlayer()
        if (fullScreen) setFullScreen(false)
        super.onDetachedFromWindow()
    }
}
