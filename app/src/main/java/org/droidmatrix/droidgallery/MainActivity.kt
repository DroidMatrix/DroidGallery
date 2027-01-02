package org.droidmatrix.droidgallery

import android.app.Activity
import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.media.MediaScannerConnection
import android.os.Environment
import android.provider.DocumentsContract
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
    private data class BoardMove(val photo: Uri, val board: Uri, val name: String) {
        val video get() = "video" in photo.pathSegments
        val item get() = if (video) "video" else "photo"
    }
    private var pendingBoardMove: BoardMove? = null
    private var setupBoardMove: BoardMove? = null
    private var movingPhoto = false
    private var currentTab = 0
    private lateinit var settingsView: GallerySettingsView
    private lateinit var vault: VaultView
    private var vaultPatternEditorOpen = false
    private var trashView: TrashView? = null
    private var trashOpen = false
    private var pendingTrashMove: Uri? = null
    private var resolvingTrashMove = false
    private var viewer: FrameLayout? = null
    private var videoLightStatus = false
    private var videoLightNavigation = false
    private lateinit var root: FrameLayout
    private var quickActions: PhotoQuickActions? = null
    private var boardPicker: BoardPickerView? = null
    private var lightStatusBeforePicker = false
    private lateinit var bar: BottomBar
    private lateinit var selectionBar: LinearLayout
    private lateinit var selectionCount: TextView
    private var selection: LinkedHashSet<Uri>? = null
    private var pendingBatch: ArrayList<Uri>? = null
    private var pendingBatchDestination: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selection = savedInstanceState?.getStringArrayList("homeSelection")?.mapTo(linkedSetOf(), Uri::parse)
        pendingBatch = savedInstanceState?.getStringArrayList("batchItems")?.mapTo(arrayListOf(), Uri::parse)
        pendingBatchDestination = savedInstanceState?.getString("batchDestination")
        pendingBoardName = savedInstanceState?.getString("pendingBoardName")
        pendingTrashMove = savedInstanceState?.getString("pendingTrashMove")?.let(Uri::parse)
        val savedPhoto = savedInstanceState?.getString("movePhotoUri")
        val savedBoard = savedInstanceState?.getString("moveBoardUri")
        if (savedPhoto != null && savedBoard != null) {
            pendingBoardMove = BoardMove(Uri.parse(savedPhoto), Uri.parse(savedBoard), savedInstanceState.getString("moveBoardName").orEmpty())
        }
        val setupPhoto = savedInstanceState?.getString("setupMovePhoto")
        val setupBoard = savedInstanceState?.getString("setupMoveBoard")
        if (setupPhoto != null && setupBoard != null) {
            setupBoardMove = BoardMove(Uri.parse(setupPhoto), Uri.parse(setupBoard), savedInstanceState.getString("setupMoveName").orEmpty())
        }
        currentTab = savedInstanceState?.getInt("currentTab") ?: 0
        trashOpen = Build.VERSION.SDK_INT >= 30 && savedInstanceState?.getBoolean("trashOpen") == true
        fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
        root = FrameLayout(this)
        boardStore = BoardsStore(this)
        fun openMedia(uri: Uri, video: Boolean, fromBoard: Boolean, position: Int = 0, autoplay: Boolean = true) {
            val mediaViewer = if (video) {
                val bars = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                videoLightStatus = bars.isAppearanceLightStatusBars
                videoLightNavigation = bars.isAppearanceLightNavigationBars
                bars.isAppearanceLightStatusBars = false
                bars.isAppearanceLightNavigationBars = false
                VideoViewer(this, uri, position, autoplay, ::addPhotoToBoard, ::movePhotoToTrash, ::setVideoFullScreen, ::closeViewer)
            } else {
                PhotoViewer(this, uri, { gallery.decodePhoto(it) },
                    { current, direction -> if (fromBoard) boardsView.adjacent(current, direction) else gallery.adjacentPhoto(current, direction) },
                    ::addPhotoToBoard, ::movePhotoToTrash, ::closeViewer)
            }
            viewer = mediaViewer
            ViewCompat.requestApplyInsets(root)
            bar.visibility = View.GONE
            mediaViewer.elevation = dp(12).toFloat()
            root.addView(mediaViewer, FrameLayout.LayoutParams(-1, -1))
        }
        gallery = GalleryView(this, { uri, video ->
            if (selection != null) toggleSelection(uri) else openMedia(uri, video, false)
        }, ::openQuickActions, homeTimeline = true)
        gallery.restoreHomeState(savedInstanceState)
        root.addView(gallery, FrameLayout.LayoutParams(-1, -1))
        accessMessage = TextView(this).apply {
            text = "Allow photos and videos to see your gallery. Tap to open Settings."
            gravity = Gravity.CENTER; textSize = 15f; setPadding(dp(24), 0, dp(24), 0)
            setOnClickListener { showTab(3) }
        }
        root.addView(accessMessage, FrameLayout.LayoutParams(-1, -1))
        boardsView = BoardsView(this, boardStore, { gallery.decodePhoto(it) }, ::requestBoardStorage,
            { uri, video -> openMedia(uri, video, true) }, ::openQuickActions)
        root.addView(boardsView, FrameLayout.LayoutParams(-1, -1))
        vault = VaultView(this) { showTab(3) }
        root.addView(vault, FrameLayout.LayoutParams(-1, -1))
        val vaultControls = vault.settingsControls {
            vaultPatternEditorOpen = true
            settingsView.visibility = View.GONE
            vault.visibility = View.VISIBLE
            vault.startPatternEditor()
        }
        settingsView = GallerySettingsView(this, ::manageMediaAccess, ::connectBoardsFolder,
            ::manageInstallAccess, ::manageMediaOperations, ::openTrash, vaultControls)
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
        installSelectionControls(dp(60), dp(16), dp(12))
        showTab(currentTab)
        renderSelection()
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val imeBottom = if (boardPicker != null) insets.getInsets(WindowInsetsCompat.Type.ime()).bottom else 0
            val activeVideo = viewer is VideoViewer && boardPicker == null
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, imeBottom))
            if (activeVideo) root.setBackgroundColor(android.graphics.Color.BLACK) else root.background = null
            insets
        }
        ViewCompat.requestApplyInsets(root)
        button.setOnClickListener { pendingApk?.let { install(it) } ?: checkForUpdates() }
        savedInstanceState?.getString("videoUri")?.let {
            openMedia(Uri.parse(it), true, false, savedInstanceState.getInt("videoPosition"), autoplay = false)
        }
    }

    private fun openQuickActions(uri: Uri, image: ImageView, x: Float?, y: Float?): PhotoQuickActions? {
        if (quickActions != null) return null
        return PhotoQuickActions.show(root, image, x, y, allowSelect = currentTab == 0) { action ->
            quickActions = null
            when (action) {
                PhotoQuickAction.BOARD -> addPhotoToBoard(uri)
                PhotoQuickAction.SHARE -> sharePhoto(this, uri)
                PhotoQuickAction.DETAILS -> showPhotoDetails(this, uri)
                PhotoQuickAction.TRASH -> movePhotoToTrash(uri)
                PhotoQuickAction.SELECT -> {
                    selection = linkedSetOf(uri)
                    renderSelection()
                }
                null -> Unit
            }
        }.also { quickActions = it }
    }

    override fun onPause() {
        (viewer as? VideoViewer)?.pausePlayback()
        super.onPause()
    }

    private fun setVideoFullScreen(enabled: Boolean) {
        val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        if (enabled) {
            controller.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onStop() {
        if (::vault.isInitialized) vault.background()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (::vault.isInitialized) vault.foreground()
        if (::gallery.isInitialized) {
            updateHomeVisibility()
            if (hasMediaAccess() && viewer == null && pendingTrashMove == null) gallery.reload()
            refreshPermissions()
            if (currentTab == 3) refreshTrash(showLoading = false)
        }
        if (awaitingPermission) {
            awaitingPermission = false
            pendingApk?.let { if (packageManager.canRequestPackageInstalls()) install(it) else status.text = "Allow installs from DroidGallery, then tap Install update." }
        }
    }

    private fun showTab(index: Int, selectBar: Boolean = true) {
        if (index != 0 && selection != null) endSelection()
        if (index != currentTab || vaultPatternEditorOpen) vault.leave()
        vaultPatternEditorOpen = false
        currentTab = index
        if (selectBar) bar.select(index, false)
        updateHomeVisibility()
        boardsView.visibility = if (index == 1) View.VISIBLE else View.GONE
        vault.visibility = if (index == 2) View.VISIBLE else View.GONE
        if (index == 2) vault.showVault()
        settingsView.visibility = if (index == 3 && !trashOpen) View.VISIBLE else View.GONE
        trashView?.visibility = if (trashOpen) View.VISIBLE else View.GONE
        bar.visibility = if (trashOpen || selection != null) View.GONE else View.VISIBLE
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
        settingsView.showMediaManagement(canManageMedia() || canManageMedia(true), hasFullBoardAccess())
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

    private fun hasFullMediaAccess(video: Boolean = false): Boolean =
        if (Build.VERSION.SDK_INT >= 33) granted(if (video) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_MEDIA_IMAGES)
        else granted(Manifest.permission.READ_EXTERNAL_STORAGE)

    private fun canManageMedia(video: Boolean = false): Boolean =
        Build.VERSION.SDK_INT >= 31 && MediaStore.canManageMedia(this) && hasFullMediaAccess(video)

    private fun canConfirmBoardMoves(video: Boolean = false): Boolean =
        canManageMedia(video) && granted(Manifest.permission.ACCESS_MEDIA_LOCATION)

    private fun hasFullBoardAccess() = canConfirmBoardMoves() && canConfirmBoardMoves(true)

    private fun manageMediaOperations() {
        if (Build.VERSION.SDK_INT < 31) return
        val actions = mutableListOf<Pair<String, (android.app.AlertDialog) -> Unit>>()
        if (!hasFullBoardAccess()) {
            actions += "Set up full access" to { dialog ->
                dialog.dismiss()
                explainMediaSetup(null)
            }
        }
        actions += "Open Android settings" to { dialog ->
            dialog.dismiss()
            openMediaManagementSettings()
        }
        actions += "Cancel" to { it.dismiss() }
        val message = when {
            hasFullBoardAccess() -> "DroidGallery confirms board moves and Trash actions. You can turn this off in Android settings."
            canManageMedia() || canManageMedia(true) -> "Trash is enabled. Finish setup to use DroidGallery’s confirmation for board moves."
            else -> "Use DroidGallery’s own confirmations for board moves and Trash actions."
        }
        FancyDialog.show(this, "Media management", message, actions = actions)
    }

    private fun openMediaManagementSettings(forSetup: Boolean = false) {
        if (Build.VERSION.SDK_INT < 31) return
        try {
            val intent = Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, Uri.parse("package:$packageName"))
            if (forSetup) startActivityForResult(intent, 206) else startActivity(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            setupBoardMove = null
            boardMessage("Media management settings are unavailable on this device.")
        }
    }

    private fun explainMediaSetup(move: BoardMove?) {
        FancyDialog.show(this, "Set up media management", "Android requires media access and Media management. It also requires photo location access for board moves. DroidGallery doesn’t read photo locations.", actions = listOf(
            "Continue" to { dialog ->
                dialog.dismiss()
                setupBoardMove = move
                continueMediaSetup()
            },
            "Cancel" to { it.dismiss() }
        ))
    }

    private fun neededMediaPermissions() = buildList {
        val move = setupBoardMove
        if (Build.VERSION.SDK_INT >= 33) {
            if (move?.video != true && !hasFullMediaAccess()) add(Manifest.permission.READ_MEDIA_IMAGES)
            if (move?.video != false && !hasFullMediaAccess(true)) add(Manifest.permission.READ_MEDIA_VIDEO)
            if (isNotEmpty() && Build.VERSION.SDK_INT >= 34) add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        } else if (!hasFullMediaAccess()) {
            add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        if (!granted(Manifest.permission.ACCESS_MEDIA_LOCATION)) add(Manifest.permission.ACCESS_MEDIA_LOCATION)
    }

    private fun hasSetupAccess(): Boolean =
        setupBoardMove?.let { canConfirmBoardMoves(it.video) } ?: hasFullBoardAccess()

    private fun continueMediaSetup() {
        if (Build.VERSION.SDK_INT < 31) return
        refreshPermissions()
        if (hasSetupAccess()) {
            val move = setupBoardMove
            setupBoardMove = null
            if (move != null) showMoveConfirmation(move)
            return
        }
        val permissions = neededMediaPermissions()
        if (permissions.isNotEmpty()) {
            val prefs = getPreferences(MODE_PRIVATE)
            if (permissions.any { prefs.getBoolean("setup:$it", false) && !shouldShowRequestPermissionRationale(it) }) {
                startActivityForResult(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")), 207)
            } else {
                prefs.edit().apply { permissions.forEach { putBoolean("setup:$it", true) } }.apply()
                requestPermissions(permissions.toTypedArray(), 102)
            }
        } else {
            openMediaManagementSettings(forSetup = true)
        }
    }

    private fun finishMediaSetupAfterPhotoAccess() {
        refreshPermissions()
        if (neededMediaPermissions().isEmpty()) {
            continueMediaSetup()
        } else {
            setupBoardMove = null
            boardMessage("Full setup needs media and photo location access.")
        }
    }

    private fun confirmManagedAction(
        enabled: Boolean,
        title: String,
        message: String,
        actionLabel: String,
        launch: () -> Unit
    ) {
        if (!enabled) {
            launch()
            return
        }
        FancyDialog.show(this, title, message, actions = listOf(
            actionLabel to { dialog -> dialog.dismiss(); launch() },
            "Cancel" to { it.dismiss() }
        ))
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
        if (Build.VERSION.SDK_INT < 30 || resolvingTrashMove || pendingTrashMove != null) return
        val video = contentResolver.getType(uri)?.startsWith("video/") == true
        val item = if (video) "video" else "photo"
        confirmManagedAction(canManageMedia(video), "Move to Trash?", "You can restore this $item from Settings → Trash.", "Move to Trash") {
            if (uri.authority == MediaStore.AUTHORITY) {
                launchTrashMove(uri, item)
            } else {
                resolvingTrashMove = true
                resolveBoardTrashUri(uri, video) { media ->
                    resolvingTrashMove = false
                    if (isFinishing || isDestroyed) return@resolveBoardTrashUri
                    if (media == null) {
                        boardMessage("Android couldn’t index this $item for Trash. The file is still in the board.")
                    } else {
                        launchTrashMove(media, item)
                    }
                }
            }
        }
    }

    private fun launchTrashMove(media: Uri, item: String) {
        try {
            val request = MediaStore.createTrashRequest(contentResolver, listOf(media), true)
            pendingTrashMove = media
            startIntentSenderForResult(request.intentSender, 203, null, 0, 0, 0)
        } catch (error: Exception) {
            pendingTrashMove = null
            android.util.Log.w("DroidGallery", "Could not start the Trash request", error)
            boardMessage("Could not move this $item to Trash.")
        }
    }

    private fun resolveBoardTrashUri(document: Uri, video: Boolean, onResolved: (Uri?) -> Unit) {
        Thread {
            val boardFile = runCatching {
                check(document.authority == "com.android.externalstorage.documents")
                val id = DocumentsContract.getDocumentId(document)
                val prefix = "primary:DCIM/DroidGallery/Boards/"
                check(id.startsWith(prefix))
                val path = id.removePrefix("primary:")
                check(path.split('/').none { it.isEmpty() || it == "." || it == ".." })
                path
            }.getOrNull()
            if (boardFile == null) {
                ui { onResolved(null) }
                return@Thread
            }

            val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
            val collection = if (video) MediaStore.Video.Media.getContentUri(volume)
                else MediaStore.Images.Media.getContentUri(volume)
            fun indexedUri(): Uri? = runCatching {
                val columns = arrayOf(MediaStore.MediaColumns._ID)
                val filter = "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?"
                val args = arrayOf(boardFile.substringBeforeLast('/') + "/", boardFile.substringAfterLast('/'))
                contentResolver.query(collection, columns, filter, args, null)?.use { cursor ->
                    if (cursor.moveToFirst()) ContentUris.withAppendedId(collection, cursor.getLong(0)) else null
                }
            }.getOrNull()

            val existing = indexedUri()
            if (existing != null) {
                ui { onResolved(existing) }
            } else {
                // Files copied directly into a board can be visible before MediaStore indexes them.
                @Suppress("DEPRECATION")
                val path = File(Environment.getExternalStorageDirectory(), boardFile).absolutePath
                try {
                    MediaScannerConnection.scanFile(applicationContext, arrayOf(path), null) { _, _ ->
                        val indexed = indexedUri()
                        ui { onResolved(indexed) }
                    }
                } catch (_: Exception) {
                    ui { onResolved(null) }
                }
            }
        }.start()
    }

    private fun handleTrashSelection(photos: List<Uri>, permanent: Boolean) {
        if (Build.VERSION.SDK_INT < 30 || photos.isEmpty()) return
        val action = if (permanent) "Delete forever" else "Restore"
        val count = if (photos.size == 1) "1 item" else "${photos.size} items"
        val message = if (permanent) "Permanently delete $count from this device?" else "Return $count to the gallery?"
        confirmManagedAction(photos.all { canManageMedia("video" in it.pathSegments) }, if (permanent) "Delete forever?" else "Restore items?", message, action) {
            try {
                val request = if (permanent) MediaStore.createDeleteRequest(contentResolver, photos)
                    else MediaStore.createTrashRequest(contentResolver, photos, false)
                startIntentSenderForResult(request.intentSender, if (permanent) 205 else 204, null, 0, 0, 0)
            } catch (_: Exception) {
                boardMessage("Could not complete the Trash action.")
                refreshTrash(showLoading = false)
            }
        }
    }

    private fun closeBoardPicker() {
        val picker = boardPicker ?: return
        viewer?.visibility = View.VISIBLE
        if (viewer == null) {
            bar.visibility = if (selection == null) View.VISIBLE else View.GONE
            selectionBar.visibility = if (selection == null) View.GONE else View.VISIBLE
        }
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            .isAppearanceLightStatusBars = lightStatusBeforePicker
        picker.close()
        val host = picker.parent as? FrameLayout
        host?.removeView(picker)
        boardPicker = null
        host?.let(ViewCompat::requestApplyInsets)
    }

    private fun closeViewer() {
        closeBoardPicker()
        val wasVideo = viewer is VideoViewer
        (viewer?.parent as? FrameLayout)?.removeView(viewer)
        viewer = null
        if (wasVideo) {
            val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            controller.isAppearanceLightStatusBars = videoLightStatus
            controller.isAppearanceLightNavigationBars = videoLightNavigation
            ViewCompat.requestApplyInsets(root)
        }
        if (::bar.isInitialized) bar.visibility = View.VISIBLE
        if (::boardsView.isInitialized && currentTab == 1) boardsView.refresh()
    }
    @Deprecated("Back button support")
    override fun onBackPressed() {
        if (vaultPatternEditorOpen) {
            showTab(3)
            return
        }
        if (quickActions != null) quickActions?.finish(null) else if (boardPicker != null) boardPicker?.back() else if (viewer != null) closeViewer() else if (selection != null) endSelection() else if (trashOpen) closeTrash() else if (currentTab == 1 && boardsView.isInsideBoard()) boardsView.goBack() else if (currentTab != 0 || !gallery.navigateUp()) super.onBackPressed()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("pendingBoardName", pendingBoardName)
        outState.putStringArrayList("homeSelection", selection?.mapTo(arrayListOf(), Uri::toString))
        outState.putStringArrayList("batchItems", pendingBatch?.mapTo(arrayListOf(), Uri::toString))
        outState.putString("batchDestination", pendingBatchDestination)
        outState.putString("movePhotoUri", pendingBoardMove?.photo?.toString())
        outState.putString("moveBoardUri", pendingBoardMove?.board?.toString())
        outState.putString("moveBoardName", pendingBoardMove?.name)
        outState.putString("setupMovePhoto", setupBoardMove?.photo?.toString())
        outState.putString("setupMoveBoard", setupBoardMove?.board?.toString())
        outState.putString("setupMoveName", setupBoardMove?.name)
        (viewer as? VideoViewer)?.let {
            outState.putString("videoUri", it.uri.toString())
            outState.putInt("videoPosition", it.positionMs())
        }
        outState.putInt("currentTab", currentTab)
        outState.putBoolean("trashOpen", trashOpen)
        outState.putString("pendingTrashMove", pendingTrashMove?.toString())
        gallery.saveHomeState(outState)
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
            206 -> {
                if (hasSetupAccess()) continueMediaSetup()
                else setupBoardMove = null
            }
            207 -> finishMediaSetupAfterPhotoAccess()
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
            203 -> {
                val moved = pendingTrashMove
                pendingTrashMove = null
                if (resultCode == RESULT_OK) {
                    if (moved != null) {
                        if (Build.VERSION.SDK_INT >= 30) trashView?.recordMove(moved)
                        gallery.removeTrashed(moved)
                    }
                    closeViewer()
                    boardMessage("Moved to Trash")
                    refreshTrash(showLoading = false)
                }
            }
            208, 209 -> {
                val items = pendingBatch.orEmpty()
                val destination = pendingBatchDestination
                pendingBatch = null
                pendingBatchDestination = null
                if (resultCode == RESULT_OK && items.isNotEmpty()) {
                    if (requestCode == 208) {
                        items.forEach { trashView?.recordMove(it) }
                        gallery.removeTrashed(items.toSet())
                        endSelection()
                        refreshTrash(showLoading = false)
                        boardMessage("Moved to Trash")
                    } else if (destination != null) {
                        completeBatchBoardMove(items, destination)
                    }
                }
            }
            204, 205 -> if (resultCode == RESULT_OK) {
                if (Build.VERSION.SDK_INT >= 30) trashView?.clearSelection()
                gallery.reload()
                refreshTrash(showLoading = false)
            }
            202 -> {
                val move = pendingBoardMove
                pendingBoardMove = null
                if (resultCode == RESULT_OK && move != null) completeBoardMove(move)
                else if (move != null) boardMessage("Move canceled")
            }
        }
    }

    private fun boardMessage(message: String) =
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()

    private fun addPhotoToBoard(uri: Uri) = openBoardPicker(uri, listOf(uri))

    private fun openBoardPicker(uri: Uri, items: List<Uri>) {
        if (Build.VERSION.SDK_INT < 30) {
            boardMessage("Moving items into a board requires Android 11 or newer.")
            return
        }
        if (movingPhoto || pendingBoardMove != null) return
        if (!boardStore.hasAccess()) { requestBoardStorage(null); return }
        val photoViewer = viewer
        (photoViewer as? VideoViewer)?.pausePlayback()
        val host = root
        if (boardPicker != null) return
        val picker = BoardPickerView(this, uri, boardStore, ::closeBoardPicker) { board, name ->
            if (selection == null) requestBoardMove(board, name, uri)
            else requestBatchBoardMove(board, name, items)
        }
        boardPicker = picker
        selectionBar.visibility = View.GONE
        photoViewer?.visibility = View.INVISIBLE
        bar.visibility = View.GONE
        val bars = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        lightStatusBeforePicker = bars.isAppearanceLightStatusBars
        bars.isAppearanceLightStatusBars = true
        picker.elevation = (photoViewer?.elevation ?: bar.elevation) + resources.displayMetrics.density
        host.addView(picker, FrameLayout.LayoutParams(-1, -1))
        picker.requestFocus()
        ViewCompat.requestApplyInsets(host)
    }

    private fun installSelectionControls(height: Int, margin: Int, bottom: Int) {
        fun label(value: String, color: Int, action: (() -> Unit)? = null) = TextView(this).apply {
            text = value
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(color)
            typeface = Typeface.DEFAULT_BOLD
            action?.let { handler -> setOnClickListener { handler() } }
        }
        fun actionLabel(value: String, icon: Int, color: Int, action: () -> Unit) =
            label(value, color, action).apply {
                gravity = Gravity.CENTER
                textSize = 12f
                val size = (22 * resources.displayMetrics.density).toInt()
                val drawable = getDrawable(icon)?.mutate()?.apply {
                    setTint(color)
                    setBounds(0, 0, size, size)
                }
                setCompoundDrawables(null, drawable, null, null)
                val inset = (6 * resources.displayMetrics.density).toInt()
                setPadding(0, inset, 0, inset)
            }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xfff7f7f7.toInt())
        }
        selectionCount = label("", Color.BLACK)
        header.addView(label("×", Color.BLACK, ::endSelection).apply {
            textSize = 28f
            contentDescription = "Cancel"
        }, LinearLayout.LayoutParams(0, -1, 1f))
        header.addView(selectionCount, LinearLayout.LayoutParams(0, -1, 1f))
        header.addView(label("Select all", Color.BLACK) {
            selection?.addAll(gallery.selectableMedia())
            renderSelection()
        }, LinearLayout.LayoutParams(0, -1, 1f))
        gallery.installSelectionHeader(header)

        selectionBar = LinearLayout(this).apply {
            background = GradientDrawable().apply {
                setColor(0xff252526.toInt())
                cornerRadius = height / 2f
            }
            elevation = bar.elevation
            visibility = View.GONE
        }
        if (Build.VERSION.SDK_INT >= 30) {
            selectionBar.addView(actionLabel("Board", R.drawable.ic_folder, Color.WHITE) {
                val items = selection.orEmpty().toList()
                items.firstOrNull()?.let { openBoardPicker(it, items) }
            }, LinearLayout.LayoutParams(0, -1, 1f))
        }
        selectionBar.addView(actionLabel("Share", R.drawable.ic_share_2, Color.WHITE, ::shareSelection), LinearLayout.LayoutParams(0, -1, 1f))
        if (Build.VERSION.SDK_INT >= 30) {
            selectionBar.addView(actionLabel("Trash", R.drawable.ic_trash, 0xffffa399.toInt(), ::trashSelection).apply {
                background = GradientDrawable().apply {
                    cornerRadius = height / 2f
                    setColor(0xff472f30.toInt())
                }
            }, LinearLayout.LayoutParams(0, -1, 1f).apply {
                val inset = (4 * resources.displayMetrics.density).toInt()
                setMargins(0, inset, inset, inset)
            })
        }
        root.addView(selectionBar, FrameLayout.LayoutParams(-1, height, Gravity.BOTTOM).apply {
            setMargins(margin, 0, margin, bottom)
        })
    }

    private fun toggleSelection(uri: Uri) {
        val items = selection ?: return
        if (!items.remove(uri)) items.add(uri)
        renderSelection()
    }

    private fun endSelection() {
        selection = null
        renderSelection()
    }

    private fun renderSelection() {
        val items = selection
        gallery.setHomeSelection(items?.toSet())
        selectionCount.text = "${items?.size ?: 0} selected"
        selectionBar.visibility = if (items == null || boardPicker != null) View.GONE else View.VISIBLE
        bar.visibility = if (items == null && boardPicker == null && viewer == null && !trashOpen) View.VISIBLE else View.GONE
        for (index in 0 until selectionBar.childCount) {
            selectionBar.getChildAt(index).apply {
                isEnabled = !items.isNullOrEmpty() && pendingBatch == null && !movingPhoto
                alpha = if (isEnabled) 1f else .42f
            }
        }
    }

    private fun shareSelection() {
        val items = ArrayList(selection.orEmpty())
        if (items.isEmpty()) return
        val types = items.map { contentResolver.getType(it)?.substringBefore('/') }.distinct()
        val type = types.singleOrNull()?.let { "$it/*" } ?: "*/*"
        val clip = android.content.ClipData.newUri(contentResolver, "Selected media", items.first())
        items.drop(1).forEach { clip.addItem(android.content.ClipData.Item(it)) }
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).setType(type)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, items)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData = clip
        startActivity(Intent.createChooser(intent, "Share selected items"))
    }

    private fun trashSelection() {
        if (Build.VERSION.SDK_INT < 30 || pendingBatch != null) return
        val items = ArrayList(selection.orEmpty())
        if (items.isEmpty()) return
        confirmManagedAction(items.all { canManageMedia("video" in it.pathSegments) },
            "Move ${items.size} items to Trash?", "You can restore them from Settings → Trash.", "Move to Trash") {
            try {
                val request = MediaStore.createTrashRequest(contentResolver, items, true)
                pendingBatch = items
                startIntentSenderForResult(request.intentSender, 208, null, 0, 0, 0)
            } catch (_: Exception) {
                pendingBatch = null
                boardMessage("Could not move the selected items to Trash.")
            }
        }
    }

    private fun requestBatchBoardMove(board: Uri, name: String, items: List<Uri>) {
        if (Build.VERSION.SDK_INT < 30 || movingPhoto || pendingBatch != null) return
        try {
            val path = boardStore.boardPath(board)
            val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.VOLUME_NAME)
            val movable = items.mapNotNull { uri ->
                checkNotNull(contentResolver.query(uri, columns, null, null, null)).use { cursor ->
                    check(cursor.moveToFirst()) { "An item is no longer available." }
                    val volume = cursor.getString(2)
                    check(volume == MediaStore.VOLUME_EXTERNAL_PRIMARY) { "All items must be on the board’s storage volume." }
                    if (cursor.getString(1) == path) null else {
                        val collection = if ("video" in uri.pathSegments) MediaStore.Video.Media.getContentUri(volume)
                            else MediaStore.Images.Media.getContentUri(volume)
                        ContentUris.withAppendedId(collection, cursor.getLong(0))
                    }
                }
            }
            if (movable.isEmpty()) {
                boardMessage("The selected items are already in $name.")
                return
            }
            confirmManagedAction(movable.all { canConfirmBoardMoves("video" in it.pathSegments) },
                "Move ${movable.size} items?", "Move them to $name.", "Move items") {
                try {
                    val request = MediaStore.createWriteRequest(contentResolver, movable)
                    pendingBatch = ArrayList(movable)
                    pendingBatchDestination = path
                    startIntentSenderForResult(request.intentSender, 209, null, 0, 0, 0)
                } catch (_: Exception) {
                    pendingBatch = null
                    pendingBatchDestination = null
                    boardMessage("Could not prepare the selected items to move.")
                }
            }
        } catch (error: Exception) {
            boardMessage(error.message ?: "Could not prepare the selected items to move.")
        }
    }

    private fun completeBatchBoardMove(items: List<Uri>, path: String) {
        movingPhoto = true
        Thread {
            val values = ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, path) }
            val moved = items.filter { uri ->
                runCatching { contentResolver.update(uri, values, null, null) == 1 }.getOrDefault(false)
            }
            ui {
                movingPhoto = false
                closeBoardPicker()
                if (moved.size == items.size) {
                    endSelection()
                } else {
                    val movedIds = moved.map(ContentUris::parseId).toSet()
                    selection?.removeAll { ContentUris.parseId(it) in movedIds }
                    renderSelection()
                }
                gallery.reload()
                boardMessage(if (moved.size == items.size) "Moved ${moved.size} items"
                    else "Moved ${moved.size} of ${items.size} items. Remaining items are still selected.")
            }
        }.start()
    }

    private fun requestBoardMove(board: Uri, name: String, source: Uri) {
        if (Build.VERSION.SDK_INT < 30 || pendingBoardMove != null || movingPhoto) return
        val video = contentResolver.getType(source)?.startsWith("video/") == true
        val item = if (video) "video" else "photo"
        try {
            val media = if (source.authority == MediaStore.AUTHORITY) source
                else MediaStore.getMediaUri(this, source) ?: error("Android could not find this $item.")
            val path = boardStore.boardPath(board)
            val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.VOLUME_NAME)
            val photo = checkNotNull(contentResolver.query(media, columns, null, null, null)).use { cursor ->
                check(cursor.moveToFirst()) { "Android could not find this $item." }
                val volume = cursor.getString(2)
                check(volume == MediaStore.VOLUME_EXTERNAL_PRIMARY) { "This $item is on a different storage volume." }
                if (cursor.getString(1) == path) {
                    boardMessage("This $item is already in $name.")
                    return
                }
                val collection = if (video) MediaStore.Video.Media.getContentUri(volume) else MediaStore.Images.Media.getContentUri(volume)
                ContentUris.withAppendedId(collection, cursor.getLong(0))
            }
            val move = BoardMove(photo, board, name)
            when {
                canConfirmBoardMoves(video) -> showMoveConfirmation(move)
                Build.VERSION.SDK_INT >= 31 -> offerMoveSetup(move)
                else -> launchBoardMove(move)
            }
        } catch (error: Exception) {
            boardMessage(error.message ?: "Could not prepare this $item to move.")
        }
    }

    private fun showMoveConfirmation(move: BoardMove) {
        confirmManagedAction(canConfirmBoardMoves(move.video), "Move ${move.item}?", "Move this ${move.item} to ${move.name}.", "Move ${move.item}") {
            launchBoardMove(move)
        }
    }

    private fun offerMoveSetup(move: BoardMove) {
        FancyDialog.show(this, "Move ${move.item}?", "Finish Media management setup to use DroidGallery’s confirmation, or let Android approve this move.", actions = listOf(
            "Set up media management" to { dialog -> dialog.dismiss(); explainMediaSetup(move) },
            "Use Android confirmation" to { dialog -> dialog.dismiss(); launchBoardMove(move) },
            "Cancel" to { it.dismiss() }
        ))
    }

    private fun launchBoardMove(move: BoardMove) {
        if (Build.VERSION.SDK_INT < 30 || pendingBoardMove != null || movingPhoto) return
        try {
            val request = MediaStore.createWriteRequest(contentResolver, listOf(move.photo))
            pendingBoardMove = move
            startIntentSenderForResult(request.intentSender, 202, null, 0, 0, 0)
        } catch (_: Exception) {
            pendingBoardMove = null
            boardMessage("Could not prepare this ${move.item} to move.")
        }
    }

    private fun completeBoardMove(move: BoardMove) {
        if (movingPhoto || Build.VERSION.SDK_INT < 30) return
        movingPhoto = true
        Thread {
            val moved = runCatching {
                val destination = boardStore.boardPath(move.board)
                val values = ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, destination) }
                check(contentResolver.update(move.photo, values, null, null) == 1) {
                    "Android couldn’t move this ${move.item}."
                }
                contentResolver.query(move.photo, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)
                    ?.use { cursor -> cursor.moveToFirst() && cursor.getString(0) == destination } == true
            }
            ui {
                movingPhoto = false
                when {
                    moved.getOrNull() == true -> {
                        closeViewer()
                        gallery.reload()
                        boardMessage(if (move.video) "Video moved" else "Photo moved")
                    }
                    moved.isSuccess -> {
                        gallery.reload()
                        if (currentTab == 1) boardsView.refresh()
                        boardMessage("Couldn’t verify the move. Check the board before retrying.")
                    }
                    else -> {
                        android.util.Log.w("DroidGallery", "Board move failed", moved.exceptionOrNull())
                        val message = if (moved.exceptionOrNull() is SecurityException) {
                            "Android didn’t allow the move. Check media access and try again."
                        } else {
                            "Couldn’t move the ${move.item}. Check that the board folder is available."
                        }
                        boardMessage(message)
                    }
                }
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
        if (requestCode == 102) finishMediaSetupAfterPhotoAccess()
    }
    private fun updateHomeVisibility() {
        val access = hasMediaAccess()
        gallery.visibility = if (currentTab == 0 && access) View.VISIBLE else View.GONE
        accessMessage.visibility = if (currentTab == 0 && !access) View.VISIBLE else View.GONE
    }
    override fun onDestroy() { quickActions?.finish(null, animate = false); closeBoardPicker(); if (::gallery.isInitialized) gallery.close(); if (::boardsView.isInitialized) boardsView.close(); if (Build.VERSION.SDK_INT >= 30) trashView?.close(); super.onDestroy() }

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
