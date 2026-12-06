package xo.desktop

import xo.core.transfer.Direction
import xo.core.transfer.HistoryEntry
import xo.core.transfer.TransferHistory
import xo.core.transfer.TransferState
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/** Transfer history in a local SQLite database file. */
class SqliteTransferHistory(file: File) : TransferHistory {
    private val conn: Connection = DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").also { c ->
        c.createStatement().use {
            it.executeUpdate(
                """
                CREATE TABLE IF NOT EXISTS transfer_history (
                    id TEXT PRIMARY KEY,
                    peer_id TEXT NOT NULL,
                    peer_name TEXT NOT NULL,
                    direction TEXT NOT NULL,
                    title TEXT NOT NULL,
                    file_count INTEGER NOT NULL,
                    total_bytes INTEGER NOT NULL,
                    state TEXT NOT NULL,
                    started_at INTEGER NOT NULL,
                    finished_at INTEGER NOT NULL,
                    saved_to TEXT,
                    error TEXT
                )
                """.trimIndent(),
            )
            it.executeUpdate("CREATE INDEX IF NOT EXISTS idx_history_finished ON transfer_history(finished_at DESC)")
        }
    }

    @Synchronized
    override fun add(entry: HistoryEntry) {
        conn.prepareStatement(
            "INSERT OR REPLACE INTO transfer_history VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
        ).use { p ->
            p.setString(1, entry.id)
            p.setString(2, entry.peerId)
            p.setString(3, entry.peerName)
            p.setString(4, entry.direction.name)
            p.setString(5, entry.title)
            p.setInt(6, entry.fileCount)
            p.setLong(7, entry.totalBytes)
            p.setString(8, entry.state.name)
            p.setLong(9, entry.startedAt)
            p.setLong(10, entry.finishedAt)
            p.setString(11, entry.savedTo)
            p.setString(12, entry.error)
            p.executeUpdate()
        }
    }

    @Synchronized
    override fun recent(limit: Int): List<HistoryEntry> =
        conn.prepareStatement("SELECT * FROM transfer_history ORDER BY finished_at DESC LIMIT ?").use { p ->
            p.setInt(1, limit)
            p.executeQuery().use { r ->
                buildList {
                    while (r.next()) {
                        add(
                            HistoryEntry(
                                id = r.getString("id"),
                                peerId = r.getString("peer_id"),
                                peerName = r.getString("peer_name"),
                                direction = Direction.valueOf(r.getString("direction")),
                                title = r.getString("title"),
                                fileCount = r.getInt("file_count"),
                                totalBytes = r.getLong("total_bytes"),
                                state = TransferState.valueOf(r.getString("state")),
                                startedAt = r.getLong("started_at"),
                                finishedAt = r.getLong("finished_at"),
                                savedTo = r.getString("saved_to"),
                                error = r.getString("error"),
                            ),
                        )
                    }
                }
            }
        }

    @Synchronized
    override fun clear() {
        conn.createStatement().use { it.executeUpdate("DELETE FROM transfer_history") }
    }
}
