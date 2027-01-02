package org.droidmatrix.droidgallery

import android.app.Activity
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

class MainActivity : Activity() {
    private var pendingApk: File? = null
    private var awaitingPermission = false
    private lateinit var status: TextView
    private lateinit var button: Button
    private lateinit var gallery: GalleryView
    private lateinit var boardStore: BoardsStore
    private lateinit var boardsView: BoardsView
    private lateinit var accessMessage: TextView
    private var pendingBoardName: String? = null
    private var currentTab = 0
    private lateinit var settingsView: GallerySettingsView
    private lateinit var vault: TextView
    private var trashView: TrashView? = null
    private var trashOpen = false
    private var viewer: PhotoViewer? = null
    private lateinit var bar: BottomBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingBoardName = savedInstanceState?.getString("pendingBoardName")
        currentTab = savedInstanceState?.getInt("currentTab") ?: 0
        trashOpen = Build.VERSION.SDK_INT >= 30 && savedInstanceState?.getBoolean("trashOpen") == true
        fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
        val root = FrameLayout(this)
        boardStore = BoardsStore(this)
        fun openMedia(uri: Uri, video: Boolean, fromBoard: Boolean) {
            if (video) {
                try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                catch (_: android.content.ActivityNotFoundException) { android.widget.Toast.makeText(this, "No video player available", android.widget.Toast.LENGTH_SHORT).show() }
            } else {
                val photoViewer = PhotoViewer(this, uri, { gallery.decodePhoto(it) }, { current, direction -> if (fromBoard) boardsView.adjacent(current, direction) else gallery.adjacentPhoto(current, direction) }, { selected -> addPhotoToBoard(selected) }, ::movePhotoToTrash) { closeViewer() }
                viewer = photoViewer
                bar.visibility = View.GONE
                photoViewer.elevation = dp(12).toFloat()
                root.addView(photoViewer, FrameLayout.LayoutParams(-1, -1))
            }
        }
        gallery = GalleryView(this) { uri, video -> openMedia(uri, video, false) }
        root.addView(gallery, FrameLayout.LayoutParams(-1, -1))
        accessMessage = TextView(this).apply {
            text = "Allow photos and videos to see your gallery. Tap to open Settings."
            gravity = Gravity.CENTER; textSize = 15f; setPadding(dp(24), 0, dp(24), 0)
            setOnClickListener { showTab(3) }
        }
        root.addView(accessMessage, FrameLayout.LayoutParams(-1, -1))
        boardsView = BoardsView(this, boardStore, { gallery.decodePhoto(it) }, ::requestBoardStorage) { uri -> openMedia(uri, false, true) }
        root.addView(boardsView, FrameLayout.LayoutParams(-1, -1))
        vault = TextView(this).apply { text = "Vault coming soon"; textSize = 28f; gravity = Gravity.CENTER }
        root.addView(vault, FrameLayout.LayoutParams(-1, -1))
        settingsView = GallerySettingsView(this, ::manageMediaAccess, ::connectBoardsFolder, ::manageInstallAccess, ::openTrash)
        if (Build.VERSION.SDK_INT >= 30) {
            trashView = TrashView(this, ::closeTrash, ::handleTrashSelection).also {
                root.addView(it, FrameLayout.LayoutParams(-1, -1))
            }
        }
        status = settingsView.updateStatus
        button = settingsView.updateButton
        root.addView(settingsView, FrameLayout.LayoutParams(-1, -1))
        bar = BottomBar(this) { showTab(it, selectBar = false) }
        root.addView(bar, FrameLayout.LayoutParams(-1, dp(60), Gravity.BOTTOM).apply { setMargins(dp(16), 0, dp(16), dp(12)) })
        showTab(currentTab)
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
        button.setOnClickListener { pendingApk?.let { install(it) } ?: checkForUpdates() }
    }

    override fun onResume() {
        super.onResume()
        if (::gallery.isInitialized) {
            updateHomeVisibility()
            if (hasMediaAccess()) { if (viewer == null) gallery.reload() }
            refreshPermissions()
            if (currentTab == 3) refreshTrash(showLoading = false)
        }
        if (awaitingPermission) {
            awaitingPermission = false
            pendingApk?.let { if (packageManager.canRequestPackageInstalls()) install(it) else status.text = "Allow installs from DroidGallery, then tap Install update." }
        }
    }

    private fun showTab(index: Int, selectBar: Boolean = true) {
        currentTab = index
        if (selectBar) bar.select(index, false)
        updateHomeVisibility()
        boardsView.visibility = if (index == 1) View.VISIBLE else View.GONE
        vault.visibility = if (index == 2) View.VISIBLE else View.GONE
        settingsView.visibility = if (index == 3 && !trashOpen) View.VISIBLE else View.GONE
        trashView?.visibility = if (trashOpen) View.VISIBLE else View.GONE
        bar.visibility = if (trashOpen) View.GONE else View.VISIBLE
        if (index == 1) {
            boardsView.refresh()
            val draft = pendingBoardName
            if (draft != null) {
                pendingBoardName = null
                boardsView.promptCreate(draft)
            }
        }
        if (index == 3) {
            refreshPermissions()
            refreshTrash(showLoading = trashOpen)
        }
    }

    private fun refreshPermissions() {
        val mediaStatus = when {
            !hasMediaAccess() -> "Access needed"
            Build.VERSION.SDK_INT >= 33 &&
                !(granted(Manifest.permission.READ_MEDIA_IMAGES) && granted(Manifest.permission.READ_MEDIA_VIDEO)) ->
                "Limited access"
            else -> "Allowed"
        }
        settingsView.showPermissions(mediaStatus, boardStore.hasAccess(), packageManager.canRequestPackageInstalls())
    }

    private fun manageMediaAccess() {
        val prefs = getPreferences(MODE_PRIVATE)
        if (hasMediaAccess() || (prefs.getBoolean("askedMedia", false) &&
                !mediaPermissions().any(::shouldShowRequestPermissionRationale))) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } else {
            prefs.edit().putBoolean("askedMedia", true).apply()
            requestPermissions(mediaPermissions(), 101)
        }
    }

    private fun manageInstallAccess() {
        startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
    }

    private fun requestBoardStorage(name: String?) {
        FancyDialog.show(this, "Connect board storage", "Allow access to DCIM from Settings.", actions = listOf(
            "Open Settings" to { dialog ->
                dialog.dismiss()
                pendingBoardName = name
                closeViewer()
                showTab(3)
            },
            "Cancel" to { dialog ->
                dialog.dismiss()
                if (name != null) boardsView.promptCreate(name)
            }
        ))
    }

    private fun openTrash() {
        if (Build.VERSION.SDK_INT < 30) return
        trashOpen = true
        showTab(3)
    }

    private fun closeTrash() {
        if (Build.VERSION.SDK_INT < 30) return
        trashView?.clearSelection()
        trashOpen = false
        showTab(3)
    }

    private fun refreshTrash(showLoading: Boolean) {
        if (Build.VERSION.SDK_INT >= 30) {
            trashView?.refresh(showLoading, settingsView::setTrashCount)
        }
    }

    private fun movePhotoToTrash(uri: Uri) {
        if (Build.VERSION.SDK_INT < 30) return
        try {
            val media = if (uri.authority == android.provider.MediaStore.AUTHORITY) uri
                else android.provider.MediaStore.getMediaUri(this, uri)
            if (media == null) {
                boardMessage("Android could not find this photo in shared media.")
                return
            }
            val request = android.provider.MediaStore.createTrashRequest(contentResolver, listOf(media), true)
            startIntentSenderForResult(request.intentSender, 203, null, 0, 0, 0)
        } catch (_: Exception) {
            boardMessage("Could not move this photo to Trash.")
        }
    }

    private fun handleTrashSelection(photos: List<Uri>, permanent: Boolean) {
        if (Build.VERSION.SDK_INT < 30 || photos.isEmpty()) return
        try {
            val request = if (permanent) android.provider.MediaStore.createDeleteRequest(contentResolver, photos)
                else android.provider.MediaStore.createTrashRequest(contentResolver, photos, false)
            startIntentSenderForResult(request.intentSender, if (permanent) 205 else 204, null, 0, 0, 0)
        } catch (_: Exception) {
            boardMessage("Could not complete the Trash action.")
            refreshTrash(showLoading = false)
        }
    }

    private fun closeViewer() {
        (viewer?.parent as? FrameLayout)?.removeView(viewer)
        viewer = null
        if (::bar.isInitialized) bar.visibility = View.VISIBLE
        if (::boardsView.isInitialized && currentTab == 1) boardsView.refresh()
    }
    @Deprecated("Back button support")
    override fun onBackPressed() {
        if (viewer != null) closeViewer() else if (trashOpen) closeTrash() else if (currentTab == 1 && boardsView.isInsideBoard()) boardsView.goBack() else super.onBackPressed()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("pendingBoardName", pendingBoardName)
        outState.putInt("currentTab", currentTab)
        outState.putBoolean("trashOpen", trashOpen)
    }

    private fun connectBoardsFolder() {
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,
                android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:DCIM"))
        }
        startActivityForResult(picker, 201)
    }

    @Deprecated("Android activity result callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            201 -> if (resultCode == RESULT_OK && data != null) {
                try {
                    boardStore.connect(checkNotNull(data.data), data.flags)
                    refreshPermissions()
                    val name = pendingBoardName
                    if (name != null) {
                        boardsView.createBoard(name)
                        pendingBoardName = null
                        showTab(1)
                        boardMessage("Board created")
                    }
                } catch (error: Exception) {
                    boardMessage(error.message ?: "Could not set up the board folder.")
                    if (boardStore.hasAccess() && pendingBoardName != null) showTab(1)
                }
            }
            203, 204, 205 -> if (resultCode == RESULT_OK) {
                if (requestCode == 203) {
                    closeViewer()
                    boardMessage("Moved to Trash")
                } else if (Build.VERSION.SDK_INT >= 30) {
                    trashView?.clearSelection()
                }
                gallery.reload()
                refreshTrash(showLoading = false)
            }
            202 -> {
                boardMessage(if (resultCode == RESULT_OK) "Photo moved" else "Copy saved. Original kept.")
                if (resultCode == RESULT_OK) closeViewer()
                gallery.reload()
            }
        }
    }

    private fun boardMessage(message: String) =
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()

    private fun addPhotoToBoard(uri: Uri) {
        if (!boardStore.hasAccess()) { requestBoardStorage(null); return }
        val boards = try { boardStore.boards() } catch (_: Exception) {
            boardMessage("Could not read the boards folder.")
            return
        }
        if (boards.isEmpty()) {
            FancyDialog.show(this, "No boards yet", "Create a board first from the Boards tab.", actions = listOf("OK" to { it.dismiss() }))
            return
        }
        FancyDialog.show(this, "Add to board", actions = boards.map { board ->
            board.name to { dialog: android.app.AlertDialog ->
                dialog.dismiss()
                chooseBoardTransfer(board, uri)
            }
        } + listOf("Cancel" to { dialog: android.app.AlertDialog -> dialog.dismiss() }))
    }

    private fun chooseBoardTransfer(board: BoardsStore.Board, source: Uri) {
        val actions = mutableListOf<Pair<String, (android.app.AlertDialog) -> Unit>>()
        actions += "Copy photo" to { dialog -> dialog.dismiss(); transferPhoto(board, source, false) }
        if (Build.VERSION.SDK_INT >= 30 && source.authority == "media") {
            actions += "Move photo" to { dialog -> dialog.dismiss(); transferPhoto(board, source, true) }
        }
        actions += "Cancel" to { it.dismiss() }
        FancyDialog.show(this, board.name, actions = actions)
    }

    private var boardTransferRunning = false

    private fun transferPhoto(board: BoardsStore.Board, source: Uri, move: Boolean) {
        if (boardTransferRunning) return
        boardTransferRunning = true
        Thread {
            val copy = runCatching { boardStore.copyPhoto(board.id, source) }
            runOnUiThread {
                boardTransferRunning = false
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (copy.isFailure) { boardMessage("Could not copy the photo."); return@runOnUiThread }
                gallery.reload()
                if (currentTab == 1) boardsView.refresh()
                if (move && Build.VERSION.SDK_INT >= 30) {
                    try {
                        val request = android.provider.MediaStore.createDeleteRequest(contentResolver, listOf(source))
                        startIntentSenderForResult(request.intentSender, 202, null, 0, 0, 0)
                    } catch (_: Exception) { boardMessage("Copy saved. Android could not remove the original.") }
                } else boardMessage("Photo copied to ${board.name}")
            }
        }.start()
    }

    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun hasMediaAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= 34) granted(Manifest.permission.READ_MEDIA_IMAGES) || granted(Manifest.permission.READ_MEDIA_VIDEO) || granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        else if (Build.VERSION.SDK_INT >= 33) granted(Manifest.permission.READ_MEDIA_IMAGES) || granted(Manifest.permission.READ_MEDIA_VIDEO)
        else granted(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    private fun mediaPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= 34) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            else if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
            else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    @Deprecated("Android permission callback")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) { updateHomeVisibility(); refreshPermissions(); if (hasMediaAccess()) gallery.reload() }
    }
    private fun updateHomeVisibility() {
        val access = hasMediaAccess()
        gallery.visibility = if (currentTab == 0 && access) View.VISIBLE else View.GONE
        accessMessage.visibility = if (currentTab == 0 && !access) View.VISIBLE else View.GONE
    }
    override fun onDestroy() { if (::gallery.isInitialized) gallery.close(); if (::boardsView.isInitialized) boardsView.close(); if (Build.VERSION.SDK_INT >= 30) trashView?.close(); super.onDestroy() }

    private fun checkForUpdates() {
        button.isEnabled = false
        status.visibility = View.VISIBLE
        status.text = "Checking for updates…"
        Thread {
            try {
                val connection = URL("https://api.github.com/repos/DroidMatrix/DroidGallery/releases?per_page=30").openConnection() as HttpURLConnection
                val releases = try {
                    connection.connectTimeout = 10000; connection.readTimeout = 10000
                    connection.setRequestProperty("Accept", "application/vnd.github+json")
                    if (connection.responseCode != 200) error("GitHub returned ${connection.responseCode}")
                    JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
                } finally { connection.disconnect() }
                val latest = (0 until releases.length()).map { releases.getJSONObject(it) }.filter { !it.optBoolean("draft") }
                    .maxByOrNull { it.optString("published_at") }
                val tag = latest?.optString("tag_name").orEmpty()
                if (latest == null || tag.removePrefix("v") == BuildConfig.VERSION_NAME) {
                    ui { status.text = if (latest == null) "No releases available yet." else "You have the latest release."; enableUpdateControls() }
                    return@Thread
                }
                val assets = latest.getJSONArray("assets")
                val asset = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.optString("name").endsWith(".apk", true) } ?: error("No APK attached to release")
                val uri = Uri.parse(asset.getString("browser_download_url"))
                require(uri.scheme == "https" && uri.host == "github.com" && uri.path?.startsWith("/DroidMatrix/DroidGallery/releases/download/") == true)
                ui { status.text = "Downloading $tag…" }
                val dir = File(cacheDir, "updates").apply { mkdirs() }
                val file = File(dir, "update.apk")
                val download = (URL(uri.toString()).openConnection() as HttpURLConnection).apply { connectTimeout = 15000; readTimeout = 30000; instanceFollowRedirects = false }
                try {
                    val location = if (download.responseCode in 300..399) download.getHeaderField("Location") else null
                    if (location != null) {
                        val target = Uri.parse(location)
                        require(target.scheme == "https" && (target.host == "release-assets.githubusercontent.com" || target.host == "objects.githubusercontent.com"))
                        val second = URL(location).openConnection() as HttpURLConnection
                        try { second.connectTimeout = 15000; second.readTimeout = 30000; second.instanceFollowRedirects = false; require(second.responseCode == 200); second.inputStream.use { input -> file.outputStream().use { output -> input.copyTo(output) } } } finally { second.disconnect() }
                    } else {
                        require(download.responseCode == 200)
                        download.inputStream.use { input -> file.outputStream().use { output -> input.copyTo(output) } }
                    }
                } finally { download.disconnect() }
                val digest = asset.optString("digest")
                if (digest.startsWith("sha256:")) {
                    val hash = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
                    require(hash.equals(digest.substringAfter(':'), true)) { "Checksum mismatch" }
                }
                verifyApk(file)
                ui { pendingApk = file; status.text = "Update $tag downloaded and verified."; button.text = "Install update"; enableUpdateControls(); install(file) }
            } catch (_: Exception) {
                ui { status.text = "Could not download or verify the update. Try again."; enableUpdateControls() }
            }
        }.start()
    }

    @Suppress("DEPRECATION")
    private fun verifyApk(file: File) {
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val archive = packageManager.getPackageArchiveInfo(file.absolutePath, flags) ?: error("Invalid APK")
        val installed = packageManager.getPackageInfo(packageName, flags)
        require(archive.packageName == packageName)
        val version = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode else archive.versionCode.toLong()
        val current = if (Build.VERSION.SDK_INT >= 28) installed.longVersionCode else installed.versionCode.toLong()
        require(version > current)
        val archiveSigners = if (Build.VERSION.SDK_INT >= 28) archive.signingInfo?.apkContentsSigners else archive.signatures
        val currentSigners = if (Build.VERSION.SDK_INT >= 28) installed.signingInfo?.apkContentsSigners else installed.signatures
        require(!archiveSigners.isNullOrEmpty() && !currentSigners.isNullOrEmpty() && archiveSigners.toSet() == currentSigners.toSet())
    }

    private fun enableUpdateControls() { button.isEnabled = true }

    private fun install(file: File) {
        if (!packageManager.canRequestPackageInstalls()) {
            awaitingPermission = true
            status.text = "Allow DroidGallery to install updates."
            manageInstallAccess()
            return
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.updates", file)
        startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
    private fun ui(action: () -> Unit) { runOnUiThread { if (!isFinishing && !isDestroyed) action() } }
}
