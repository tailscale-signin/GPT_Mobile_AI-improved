package androidx.sqlite.db
// Compile-only Android database interfaces. SQL/Room integration remains a CI test.
class SimpleSQLiteQuery(val sql: String, val bindArgs: Array<out Any?> = emptyArray())
interface SupportSQLiteDatabase {
    fun query(query: SimpleSQLiteQuery): android.database.Cursor
}
