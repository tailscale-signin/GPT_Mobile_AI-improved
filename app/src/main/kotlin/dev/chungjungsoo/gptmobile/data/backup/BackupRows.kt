package dev.chungjungsoo.gptmobile.data.backup

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.Closeable

/**
 * Copies table rows without depending on the size of a cursor window.
 *
 * The app's own encrypted database grows its window until a row fits. Android's SQLite, which
 * opens the portable copy inside a backup, stops at about 2 MB. A long chat with saved debug
 * requests could therefore be stored and exported but never read back. Rows are measured first,
 * read in pages that always fit, and a larger row is moved in pieces.
 */
internal object BackupRows {
    /** Rows between two progress and cancellation points. */
    const val PAGE_ROWS = 128

    /** Half of Android's default window, so a page and its bookkeeping always fit. */
    const val PAGE_BYTES = 1024L * 1024

    /** Maximum bytes in one imported value, including captured debug requests. */
    const val MAX_VALUE_BYTES = 128L * 1024 * 1024

    class Column(val name: String, val expression: String = quote(name))

    /** One prepared insert. Values are null, Long, Double, String or ByteArray. */
    interface Insert : Closeable {
        fun bind(index: Int, value: Any?)
        fun execute()
    }

    fun interface Target {
        fun prepare(sql: String): Insert
    }

    fun target(database: SupportSQLiteDatabase): Target = Target { sql ->
        val statement = database.compileStatement(sql)
        object : Insert {
            override fun bind(index: Int, value: Any?) = when (value) {
                null -> statement.bindNull(index)
                is Long -> statement.bindLong(index, value)
                is Double -> statement.bindDouble(index, value)
                is ByteArray -> statement.bindBlob(index, value)
                else -> statement.bindString(index, value as String)
            }

            override fun execute() {
                statement.executeInsert()
            }

            override fun close() = statement.close()
        }
    }

    fun target(database: SQLiteDatabase): Target = Target { sql ->
        val statement = database.compileStatement(sql)
        object : Insert {
            override fun bind(index: Int, value: Any?) = when (value) {
                null -> statement.bindNull(index)
                is Long -> statement.bindLong(index, value)
                is Double -> statement.bindDouble(index, value)
                is ByteArray -> statement.bindBlob(index, value)
                else -> statement.bindString(index, value as String)
            }

            override fun execute() {
                statement.executeInsert()
            }

            override fun close() = statement.close()
        }
    }

    /** [where] limits the copied rows and must not depend on bound values. */
    fun copy(
        source: SupportSQLiteDatabase,
        table: String,
        columns: List<Column>,
        target: Target,
        where: String? = null,
        checkActive: () -> Unit = {},
        onRowsCopied: (Int) -> Unit = {}
    ) {
        checkActive()
        if (columns.isEmpty()) return
        val insertInto = "INSERT INTO ${quote(table)} (${columns.joinToString { quote(it.name) }}) VALUES "
        target.prepare(insertInto + columns.joinToString(prefix = "(", postfix = ")") { "?" }).use { insert ->
            val from = quote(table)
            val projection = columns.joinToString { "${it.expression} AS ${quote(it.name)}" }
            val key = rowKey(source, table)
            if (key == null) {
                source.query("SELECT $projection FROM $from" + where?.let { " WHERE $it" }.orEmpty()).use { rows ->
                    insertPage(rows, columns.size, insert, checkActive, onRowsCopied)
                }
                return
            }
            val filter = where?.let { " AND ($it)" }.orEmpty()
            // Integers and reals are at most eight bytes. Only stored text and blobs need measuring.
            val size = columns.joinToString(" + ") { "IFNULL(LENGTH(CAST(${it.expression} AS BLOB)), 0)" }
            // Seek after the last key, with no sentinel or arithmetic that could drop the
            // smallest or largest signed rowid.
            var after: Long? = null
            while (true) {
                checkActive()
                val previous = after
                val sql = "SELECT $from.$key, $size FROM $from WHERE ${if (previous == null) "1" else "$from.$key > ?"}$filter ORDER BY $from.$key LIMIT $PAGE_ROWS"
                val sizes = (if (previous == null) source.query(sql) else source.query(sql, arrayOf<Any>(previous))).use { rows ->
                    buildList { while (rows.moveToNext()) add(rows.getLong(0) to rows.getLong(1)) }
                }
                if (sizes.isEmpty()) return
                check(previous == null || sizes.first().first > previous) { "The backup table could not be read in order." }
                pages(sizes).forEach { page ->
                    val first = page.first()
                    if (first.second > PAGE_BYTES) {
                        checkActive()
                        copyLargeRow(source, from, "$from.$key", first.first, columns, insertInto, target)
                        onRowsCopied(1)
                    } else {
                        source.query(
                            "SELECT $projection FROM $from WHERE $from.$key BETWEEN ? AND ?$filter ORDER BY $from.$key",
                            arrayOf<Any>(first.first, page.last().first)
                        ).use { rows -> insertPage(rows, columns.size, insert, checkActive, onRowsCopied) }
                    }
                }
                if (sizes.size < PAGE_ROWS) return
                after = sizes.last().first
            }
        }
    }

    /** A row above the limit is always alone. */
    internal fun pages(sizes: List<Pair<Long, Long>>): List<List<Pair<Long, Long>>> = buildList {
        var page = mutableListOf<Pair<Long, Long>>()
        var bytes = 0L
        for (row in sizes) {
            if (page.isNotEmpty() && bytes + row.second > PAGE_BYTES) {
                add(page)
                page = mutableListOf()
                bytes = 0L
            }
            page.add(row)
            bytes += row.second
        }
        if (page.isNotEmpty()) add(page)
    }

    private fun insertPage(rows: Cursor, count: Int, insert: Insert, checkActive: () -> Unit, onRowsCopied: (Int) -> Unit) {
        var copied = 0
        while (rows.moveToNext()) {
            if (copied == 0) checkActive()
            for (index in 0 until count) insert.bind(index + 1, value(rows, index))
            insert.execute()
            if (++copied == PAGE_ROWS) {
                onRowsCopied(copied)
                copied = 0
            }
        }
        if (copied > 0) onRowsCopied(copied)
    }

    private fun value(rows: Cursor, index: Int): Any? = when (rows.getType(index)) {
        Cursor.FIELD_TYPE_NULL -> null
        Cursor.FIELD_TYPE_INTEGER -> rows.getLong(index)
        Cursor.FIELD_TYPE_FLOAT -> rows.getDouble(index)
        Cursor.FIELD_TYPE_BLOB -> rows.getBlob(index)
        else -> rows.getString(index)
    }

    private fun copyLargeRow(
        source: SupportSQLiteDatabase,
        from: String,
        key: String,
        row: Long,
        columns: List<Column>,
        insertInto: String,
        target: Target
    ) {
        val shape = source.query(
            "SELECT " + columns.joinToString { "typeof(${it.expression}), IFNULL(LENGTH(CAST(${it.expression} AS BLOB)), 0)" } + " FROM $from WHERE $key = ?",
            arrayOf<Any>(row)
        ).use { rows ->
            check(rows.moveToFirst()) { "A backup record changed while it was being read." }
            columns.indices.map { rows.getString(it * 2) to rows.getLong(it * 2 + 1) }
        }
        // Text above the limit travels as its exact stored bytes and becomes text again on insert.
        val large = shape.map { (type, bytes) -> bytes > LARGE_VALUE && (type == "text" || type == "blob") }
        val placeholders = columns.indices.joinToString(prefix = "(", postfix = ")") { if (large[it] && shape[it].first == "text") "CAST(? AS TEXT)" else "?" }
        target.prepare(insertInto + placeholders).use { insert ->
            columns.forEachIndexed { index, column ->
                insert.bind(
                    index + 1,
                    if (large[index]) {
                        readPieces(source, "SELECT substr(CAST(${column.expression} AS BLOB), ?, ?) FROM $from WHERE $key = ?", row, shape[index].second)
                    } else {
                        source.query("SELECT ${column.expression} FROM $from WHERE $key = ?", arrayOf<Any>(row)).use {
                            check(it.moveToFirst()) { "A backup record changed while it was being read." }
                            value(it, 0)
                        }
                    }
                )
            }
            insert.execute()
        }
    }

    /** Reads one stored text value of any size. */
    fun text(source: SupportSQLiteDatabase, table: String, column: String, keyColumn: String, key: Any): String? {
        val from = quote(table)
        val where = "${quote(keyColumn)} = ?"
        val bytes = source.query("SELECT LENGTH(CAST(${quote(column)} AS BLOB)) FROM $from WHERE $where", arrayOf(key)).use {
            if (!it.moveToFirst() || it.isNull(0)) return null
            it.getLong(0)
        }
        return readPieces(source, "SELECT substr(CAST(${quote(column)} AS BLOB), ?, ?) FROM $from WHERE $where", key, bytes).decodeToString()
    }

    private fun readPieces(source: SupportSQLiteDatabase, sql: String, key: Any, bytes: Long): ByteArray {
        require(bytes <= MAX_VALUE_BYTES) { "One saved record is too large for this device." }
        val output = ByteArray(bytes.toInt())
        var filled = 0
        while (filled < output.size) {
            val piece = source.query(sql, arrayOf(filled + 1L, PIECE_BYTES, key)).use {
                check(it.moveToFirst() && !it.isNull(0)) { "A backup record changed while it was being read." }
                it.getBlob(0)
            }
            check(piece.isNotEmpty() && piece.size <= output.size - filled) { "A backup record changed while it was being read." }
            piece.copyInto(output, filled)
            filled += piece.size
        }
        return output
    }

    /** Use a SQLite alias only when its name is absent from the declaration: a column with that name can repeat or be null. */
    private fun rowKey(source: SupportSQLiteDatabase, table: String): String? {
        val definition = source.query("SELECT sql FROM sqlite_master WHERE type='table' AND name=?", arrayOf(table)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        return definition?.takeUnless { it.contains("WITHOUT", true) || it.contains("VIRTUAL", true) }?.let { sql ->
            listOf("_rowid_", "rowid", "oid").firstOrNull { !sql.contains(it, true) }
        }
    }

    fun quote(name: String): String = "\"${name.replace("\"", "\"\"")}\""

    private const val LARGE_VALUE = 256L * 1024
    private const val PIECE_BYTES = 1024L * 1024
}
