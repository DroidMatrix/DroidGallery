package org.droidmatrix.droidgallery

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document

/** Board names and membership come directly from shared storage. */
class BoardsStore(context: Context) {
    private val resolver = context.contentResolver
    private val trashedMediaName = Regex("""[.]trashed-\d+-.+""")
    private val preferences = context.getSharedPreferences("board_folder", Context.MODE_PRIVATE)

    data class Board(val id: Uri, val name: String, val count: Int, val covers: List<Uri>)
    private data class Entry(val uri: Uri, val name: String, val mime: String, val modified: Long)
    class NameConflict : IllegalArgumentException("A folder with this name already exists")

    private fun tree(): Uri? = preferences.getString("tree", null)?.let(Uri::parse)

    fun hasAccess(): Boolean = resolver.persistedUriPermissions.any {
        it.uri == tree() && it.isReadPermission && it.isWritePermission
    }

    fun connect(uri: Uri, flags: Int) {
        require(uri.authority == "com.android.externalstorage.documents" &&
            DocumentsContract.getTreeDocumentId(uri) in setOf("primary:DCIM", "primary:DCIM/DroidGallery/Boards")) {
            "Select Internal storage → DCIM."
        }
        val modes = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        require(flags and modes == modes) { "Allow read and write access to DCIM." }
        resolver.takePersistableUriPermission(uri, modes)
        root(uri)
        preferences.edit().putString("tree", uri.toString()).apply()
    }

    private fun root(tree: Uri = checkNotNull(tree())): Uri {
        val id = DocumentsContract.getTreeDocumentId(tree)
        val directory = DocumentsContract.buildDocumentUriUsingTree(tree, id)
        if (id.endsWith("/Boards")) return directory
        return folder(folder(directory, "DroidGallery"), "Boards")
    }

    private fun children(parent: Uri): List<Entry> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(parent, DocumentsContract.getDocumentId(parent))
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_LAST_MODIFIED)
        return checkNotNull(resolver.query(uri, columns, null, null, null)).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(Entry(DocumentsContract.buildDocumentUriUsingTree(parent, cursor.getString(0)),
                        cursor.getString(1), cursor.getString(2), cursor.getLong(3)))
                }
            }
        }
    }

    private fun folder(parent: Uri, name: String): Uri {
        val existing = children(parent).firstOrNull { it.name == name }
        if (existing != null) {
            check(existing.mime == Document.MIME_TYPE_DIR) { "$name is already used by a file" }
            return existing.uri
        }
        return checkNotNull(DocumentsContract.createDocument(resolver, parent, Document.MIME_TYPE_DIR, name))
    }

    fun create(name: String) = with(root()) {
        validateName(name)
        val existing = children(this).firstOrNull {
            it.mime == Document.MIME_TYPE_DIR && it.name.equals(name, ignoreCase = true)
        }
        if (existing != null && isRemoved(existing.uri) && children(existing.uri).all(::canRemoveBoardWith)) {
            markRemoved(existing.uri, false)
            existing.uri
        } else {
            checkName(name, this)
            folder(this, name)
        }
    }

    fun rename(id: Uri, name: String) {
        checkName(name, root(), id)
        if (children(root()).firstOrNull { it.uri == id }?.name == name) return
        checkNotNull(DocumentsContract.renameDocument(resolver, id, name))
    }

    fun validateName(name: String) {
        require(name.length in 1..80 && !name.startsWith('.') &&
            name.none { it.isISOControl() || it in "/\\:*?\"<>|" } &&
            name.toByteArray().size <= 240) { "Enter a folder name without a leading dot or special characters" }
    }

    private fun checkName(name: String, parent: Uri, except: Uri? = null) {
        validateName(name)
        if (children(parent).any { it.uri != except && it.name.equals(name, ignoreCase = true) }) throw NameConflict()
    }

    private fun isMediaMarker(entry: Entry) =
        entry.name == ".nomedia" && entry.mime != Document.MIME_TYPE_DIR

    private fun isTrashedMedia(entry: Entry) =
        entry.mime != Document.MIME_TYPE_DIR && trashedMediaName.matches(entry.name)

    private fun canRemoveBoardWith(entry: Entry) = isMediaMarker(entry) || isTrashedMedia(entry)

    private fun isRemoved(id: Uri) = preferences.getBoolean("removed:$id", false)

    private fun markRemoved(id: Uri, removed: Boolean) {
        val key = "removed:$id"
        preferences.edit().apply { if (removed) putBoolean(key, true) else remove(key) }.apply()
    }

    fun delete(id: Uri): Boolean {
        val contents = children(id)
        val blockers = contents.filterNot(::canRemoveBoardWith)
        check(blockers.isEmpty()) {
            "This folder contains files or subfolders that Boards doesn’t show. Move them in Files before deleting the board."
        }
        if (contents.any(::isTrashedMedia)) {
            markRemoved(id, true)
            return false
        }
        check(DocumentsContract.deleteDocument(resolver, id)) { "Could not delete the folder." }
        markRemoved(id, false)
        return true
    }

    fun boardPath(board: Uri): String {
        val entry = children(root()).firstOrNull { it.uri == board && it.mime == Document.MIME_TYPE_DIR }
            ?: error("The board folder is unavailable.")
        return "DCIM/DroidGallery/Boards/${entry.name}/"
    }

    data class Member(val uri: Uri, val video: Boolean)

    fun members(id: Uri): List<Member> = mediaMembers(children(id))

    private fun mediaMembers(entries: List<Entry>): List<Member> = entries
        .filter { (it.mime.startsWith("image/") || it.mime.startsWith("video/")) && !it.name.startsWith('.') }
        .sortedByDescending { it.modified }
        .map { Member(it.uri, it.mime.startsWith("video/")) }

    fun boards(filter: String = ""): List<Board> {
        if (!hasAccess()) return emptyList()
        return children(root()).filter {
            it.mime == Document.MIME_TYPE_DIR && it.name.contains(filter, ignoreCase = true)
        }.sortedBy { it.name.lowercase() }.mapNotNull {
            val contents = children(it.uri)
            if (isRemoved(it.uri)) {
                if (contents.all(::canRemoveBoardWith)) {
                    // Keep the original folder available for Android to restore trashed items.
                    if (contents.none(::isTrashedMedia)) runCatching { delete(it.uri) }
                    return@mapNotNull null
                }
                markRemoved(it.uri, false)
            }
            val media = mediaMembers(contents)
            Board(it.uri, it.name, media.size, media.take(3).map(Member::uri))
        }
    }
}
