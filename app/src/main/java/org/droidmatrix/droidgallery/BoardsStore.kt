package org.droidmatrix.droidgallery

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns

/** Board names and membership come directly from shared storage. */
class BoardsStore(context: Context) {
    private val resolver = context.contentResolver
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
        checkName(name, this)
        folder(this, name)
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

    fun delete(id: Uri) {
        check(children(id).isEmpty()) { "Empty the folder in Files before deleting this board." }
        check(DocumentsContract.deleteDocument(resolver, id)) { "Could not delete the folder." }
    }

    fun copyPhoto(board: Uri, source: Uri): Uri {
        val mime = resolver.getType(source)?.takeIf { it.startsWith("image/") }
            ?: error("Could not identify the source image.")
        val name = resolver.query(source, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Photo"
        val target = checkNotNull(DocumentsContract.createDocument(resolver, board, mime, name))
        try {
            checkNotNull(resolver.openInputStream(source)).use { input ->
                checkNotNull(resolver.openOutputStream(target)).use { output ->
                    check(input.copyTo(output) > 0) { "The source image is empty." }
                }
            }
            return target
        } catch (failure: Exception) {
            try { DocumentsContract.deleteDocument(resolver, target) } catch (cleanup: Exception) {
                failure.addSuppressed(cleanup)
            }
            throw failure
        }
    }

    fun members(id: Uri): List<Uri> = children(id)
        .filter { it.mime.startsWith("image/") && !it.name.startsWith('.') }
        .sortedByDescending { it.modified }
        .map { it.uri }

    fun boards(filter: String = ""): List<Board> {
        if (!hasAccess()) return emptyList()
        return children(root()).filter {
            it.mime == Document.MIME_TYPE_DIR && it.name.contains(filter, ignoreCase = true)
        }.sortedBy { it.name.lowercase() }.map {
            val photos = members(it.uri)
            Board(it.uri, it.name, photos.size, photos.take(3))
        }
    }
}
