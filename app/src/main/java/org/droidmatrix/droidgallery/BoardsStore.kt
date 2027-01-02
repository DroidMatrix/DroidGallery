package org.droidmatrix.droidgallery

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri

/** Boards store references only; original media is never moved or copied. */
class BoardsStore(context: Context) : SQLiteOpenHelper(context.applicationContext, "boards.db", null, 1) {
    data class Board(val id: Long, val name: String, val count: Int, val covers: List<Uri>)
    override fun onConfigure(db: SQLiteDatabase) { db.setForeignKeyConstraintsEnabled(true) }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE boards (id INTEGER PRIMARY KEY, name TEXT NOT NULL COLLATE NOCASE UNIQUE)")
        db.execSQL("CREATE TABLE board_items (board_id INTEGER NOT NULL REFERENCES boards(id) ON DELETE CASCADE, uri TEXT NOT NULL, added INTEGER NOT NULL, PRIMARY KEY(board_id, uri))")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    fun create(name: String): Long {
        require(name.isNotBlank() && name.length <= 80)
        return writableDatabase.insertOrThrow("boards", null, ContentValues().apply { put("name", name.trim()) })
    }
    fun rename(id: Long, name: String) {
        require(name.isNotBlank() && name.length <= 80)
        writableDatabase.update("boards", ContentValues().apply { put("name", name.trim()) }, "id=?", arrayOf(id.toString()))
    }
    fun delete(id: Long) { writableDatabase.delete("boards", "id=?", arrayOf(id.toString())) }
    fun add(boardId: Long, uri: Uri): Boolean = writableDatabase.insertWithOnConflict("board_items", null,
        ContentValues().apply { put("board_id", boardId); put("uri", uri.toString()); put("added", System.currentTimeMillis()) }, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    fun members(boardId: Long): List<Uri> = readableDatabase.rawQuery("SELECT uri FROM board_items WHERE board_id=? ORDER BY added DESC, rowid DESC", arrayOf(boardId.toString())).use { c ->
        buildList { while (c.moveToNext()) add(Uri.parse(c.getString(0))) }
    }
    fun boards(filter: String = ""): List<Board> = readableDatabase.rawQuery("SELECT b.id,b.name,COUNT(i.uri) FROM boards b LEFT JOIN board_items i ON i.board_id=b.id WHERE instr(lower(b.name), lower(?)) > 0 OR ? = '' GROUP BY b.id ORDER BY b.name COLLATE NOCASE", arrayOf(filter, filter)).use { c ->
        buildList { while (c.moveToNext()) { val id = c.getLong(0); add(Board(id, c.getString(1), c.getInt(2), members(id).take(3))) } }
    }
}
