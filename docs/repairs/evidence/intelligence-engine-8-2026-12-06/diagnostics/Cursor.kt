package android.database
interface Cursor : java.io.Closeable {
    fun moveToFirst(): Boolean
    fun getLong(index: Int): Long
    fun getDouble(index: Int): Double
    fun getString(index: Int): String
    fun getBlob(index: Int): ByteArray
}
