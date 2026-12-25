package androidx.room

/** Annotation-only ports; Room generation and Android persistence are not host qualified. */
annotation class Entity(val tableName: String = "", val indices: Array<Index> = [], val primaryKeys: Array<String> = [])
annotation class Index(val value: Array<String>)
annotation class PrimaryKey
