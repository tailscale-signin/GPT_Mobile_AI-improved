package androidx.room

annotation class Entity(val tableName: String)
annotation class ColumnInfo(val name: String, val defaultValue: String = "")
annotation class PrimaryKey(val autoGenerate: Boolean = false)
