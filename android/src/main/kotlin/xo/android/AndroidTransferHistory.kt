package xo.android

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import xo.core.transfer.Direction
import xo.core.transfer.HistoryEntry
import xo.core.transfer.TransferHistory
import xo.core.transfer.TransferState
import xo.core.transfer.openedWith
import xo.core.transfer.sealedWith

/** Transfer history in the app's private SQLite database. With a [store], names, titles and paths are encrypted. */
class AndroidTransferHistory(context: Context, private val store: xo.core.security.SecureStore? = null) : TransferHistory {
    private val db = object : SQLiteOpenHelper(context, "transfers.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE transfer_history (
                    id TEXT PRIMARY KEY, peer_id TEXT NOT NULL, peer_name TEXT NOT NULL,
                    direction TEXT NOT NULL, title TEXT NOT NULL, file_count INTEGER NOT NULL,
                    total_bytes INTEGER NOT NULL, state TEXT NOT NULL, started_at INTEGER NOT NULL,
                    finished_at INTEGER NOT NULL, saved_to TEXT, error TEXT
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX idx_history_finished ON transfer_history(finished_at DESC)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    init {
        // Rows from an earlier version are plain: encrypt them once.
        if (store != null) runCatching {
            val plain = db.readableDatabase.rawQuery("SELECT COUNT(*) FROM transfer_history WHERE title NOT LIKE 'xe1:%'", null).use { c -> c.moveToFirst(); c.getInt(0) }
            if (plain > 0) recent(Int.MAX_VALUE).forEach(::add)
        }
    }

    override fun add(plain: HistoryEntry) {
        val entry = plain.sealedWith(store)
        val v = ContentValues().apply {
            put("id", entry.id)
            put("peer_id", entry.peerId)
            put("peer_name", entry.peerName)
            put("direction", entry.direction.name)
            put("title", entry.title)
            put("file_count", entry.fileCount)
            put("total_bytes", entry.totalBytes)
            put("state", entry.state.name)
            put("started_at", entry.startedAt)
            put("finished_at", entry.finishedAt)
            put("saved_to", entry.savedTo)
            put("error", entry.error)
        }
        db.writableDatabase.insertWithOnConflict("transfer_history", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun recent(limit: Int): List<HistoryEntry> =
        db.readableDatabase.query("transfer_history", null, null, null, null, null, "finished_at DESC", limit.toString()).use { c ->
            buildList {
                while (c.moveToNext()) {
                    fun s(col: String) = c.getString(c.getColumnIndexOrThrow(col))
                    fun l(col: String) = c.getLong(c.getColumnIndexOrThrow(col))
                    add(
                        HistoryEntry(
                            id = s("id"), peerId = s("peer_id"), peerName = s("peer_name"),
                            direction = Direction.valueOf(s("direction")), title = s("title"),
                            fileCount = l("file_count").toInt(), totalBytes = l("total_bytes"),
                            state = TransferState.valueOf(s("state")), startedAt = l("started_at"),
                            finishedAt = l("finished_at"), savedTo = s("saved_to"), error = s("error"),
                        ).openedWith(store),
                    )
                }
            }
        }

    override fun clear() {
        db.writableDatabase.delete("transfer_history", null, null)
    }
}
