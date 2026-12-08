package jp.nico2525.sukashimap.data

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.io.File

/** Tab-separated asset tables (static reference data kept out of the code). */
fun Context.tsv(name: String): List<List<String>> =
    assets.open(name).bufferedReader().readLines().filter { it.isNotBlank() }.map { it.split('\t') }

/** Copies a bundled SQLite asset once and opens it read-only. */
fun Context.openAssetDatabase(asset: String, fileName: String, minBytes: Long): SQLiteDatabase {
    val file = getDatabasePath(fileName)
    if (!file.exists() || file.length() < minBytes) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "$fileName.tmp")
        assets.open(asset).use { input -> tmp.outputStream().use { input.copyTo(it) } }
        file.delete()
        tmp.renameTo(file)
    }
    return SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
}

fun <T> SQLiteDatabase.rows(sql: String, args: List<Any>, row: (Cursor) -> T): List<T> =
    rawQuery(sql, args.map { it.toString() }.toTypedArray()).use { c -> buildList { while (c.moveToNext()) add(row(c)) } }

data class AirlineEntry(val code: String, val shortName: String, val fullName: String) {
    val label: String get() = if (shortName.equals(fullName, ignoreCase = true)) "$code: $fullName" else "$code: $shortName ($fullName)"
}

object AirlinesCatalog {
    fun search(all: List<AirlineEntry>, query: String, limit: Int = 25): List<AirlineEntry> {
        val q = query.trim()
        if (q.isEmpty()) return all.take(limit)
        fun score(e: AirlineEntry): Int? = when {
            e.code.equals(q, ignoreCase = true) -> 0
            e.shortName.equals(q, ignoreCase = true) -> 1
            e.code.startsWith(q, ignoreCase = true) -> 2
            e.shortName.startsWith(q, ignoreCase = true) -> 3
            e.fullName.startsWith(q, ignoreCase = true) -> 4
            e.shortName.contains(q, ignoreCase = true) || e.fullName.contains(q, ignoreCase = true) -> 5
            else -> null
        }
        return all.mapNotNull { e -> score(e)?.let { it to e } }.sortedBy { it.first }.map { it.second }.take(limit)
    }
}
