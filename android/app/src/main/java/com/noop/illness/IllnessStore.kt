package com.noop.illness

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.noop.analytics.lab.IllnessPattern
import org.json.JSONArray
import org.json.JSONObject

/**
 * The illnesses the wearer has logged and the early signs the app has shown them. A standalone SQLite
 * file on the phone; nothing here is sent anywhere. It is not part of the app's backup file, which is
 * why [exportJson] / [importJson] exist: the log only pays off over a year or more.
 */
class IllnessStore private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "noop_illness.db", null, 1) {

    /** Days are epoch days (LocalDate.toEpochDay). [end] is the last sick day; null while still unwell. */
    data class Stored(val id: Long, val start: Long, val end: Long?, val symptoms: List<String>) {
        val episode: IllnessPattern.Episode get() = IllnessPattern.Episode(start, end)
    }

    /** An early sign shown on [day]. [response] is "fine", "sick" or null when it was not answered. */
    data class Sign(val day: Long, val kind: String, val response: String?)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE episodes (id INTEGER PRIMARY KEY AUTOINCREMENT, start_day INTEGER NOT NULL, end_day INTEGER, symptoms TEXT NOT NULL)")
        db.execSQL("CREATE TABLE signs (day INTEGER PRIMARY KEY, kind TEXT NOT NULL, response TEXT)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    @Synchronized
    fun episodes(): List<Stored> {
        val out = ArrayList<Stored>()
        readableDatabase.rawQuery("SELECT id, start_day, end_day, symptoms FROM episodes ORDER BY start_day", null).use { c ->
            while (c.moveToNext()) {
                out.add(
                    Stored(
                        id = c.getLong(0), start = c.getLong(1), end = if (c.isNull(2)) null else c.getLong(2),
                        symptoms = c.getString(3).split('|').filter { it.isNotBlank() },
                    ),
                )
            }
        }
        return out
    }

    private fun insert(db: SQLiteDatabase, start: Long, end: Long?, symptoms: List<String>) {
        val v = ContentValues().apply {
            put("start_day", start)
            if (end != null) put("end_day", end) else putNull("end_day")
            put("symptoms", symptoms.distinct().joinToString("|"))
        }
        db.insert("episodes", null, v)
    }

    /**
     * Log an illness. One that touches an existing one (overlapping, or starting within three days of
     * its end) is joined to it rather than stored beside it, with the symptoms of both.
     */
    @Synchronized
    fun add(start: Long, end: Long?, symptoms: List<String>) {
        val existing = episodes()
        val merged = IllnessPattern.merge(existing.map { it.episode }, IllnessPattern.Episode(start, end))
        val db = writableDatabase
        db.beginTransaction()
        try {
            // Rows that no longer appear as they were have been absorbed into a joined illness.
            val absorbed = existing.filter { it.episode !in merged }
            absorbed.forEach { db.delete("episodes", "id = ?", arrayOf(it.id.toString())) }
            val created = merged.firstOrNull { m -> existing.none { it.episode == m } }
            if (created != null) {
                insert(db, created.start, created.end, absorbed.flatMap { it.symptoms } + symptoms)
            } else {
                // The same illness logged again (an import run twice): only its symptoms can be new.
                existing.firstOrNull { it.start == start }?.let { same ->
                    val v = ContentValues().apply { put("symptoms", (same.symptoms + symptoms).distinct().joinToString("|")) }
                    db.update("episodes", v, "id = ?", arrayOf(same.id.toString()))
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun update(id: Long, start: Long, end: Long?, symptoms: List<String>) {
        val v = ContentValues().apply {
            put("start_day", start)
            if (end != null) put("end_day", end) else putNull("end_day")
            put("symptoms", symptoms.distinct().joinToString("|"))
        }
        writableDatabase.update("episodes", v, "id = ?", arrayOf(id.toString()))
    }

    @Synchronized
    fun delete(id: Long) {
        writableDatabase.delete("episodes", "id = ?", arrayOf(id.toString()))
    }

    /** Remember that an early sign was shown on [day] (kept once per day; an answer is not overwritten). */
    @Synchronized
    fun recordSign(day: Long, kind: String) {
        val v = ContentValues().apply { put("day", day); put("kind", kind) }
        writableDatabase.insertWithOnConflict("signs", null, v, SQLiteDatabase.CONFLICT_IGNORE)
    }

    @Synchronized
    fun answerSign(day: Long, kind: String, response: String) {
        recordSign(day, kind)
        val v = ContentValues().apply { put("response", response) }
        writableDatabase.update("signs", v, "day = ?", arrayOf(day.toString()))
    }

    @Synchronized
    fun signs(): List<Sign> {
        val out = ArrayList<Sign>()
        readableDatabase.rawQuery("SELECT day, kind, response FROM signs ORDER BY day", null).use { c ->
            while (c.moveToNext()) out.add(Sign(c.getLong(0), c.getString(1), if (c.isNull(2)) null else c.getString(2)))
        }
        return out
    }

    fun exportJson(): String {
        val eps = JSONArray()
        episodes().forEach { e ->
            eps.put(
                JSONObject().put("start", e.start).put("end", e.end ?: JSONObject.NULL)
                    .put("symptoms", JSONArray(e.symptoms)),
            )
        }
        val sg = JSONArray()
        signs().forEach { s ->
            sg.put(JSONObject().put("day", s.day).put("kind", s.kind).put("response", s.response ?: JSONObject.NULL))
        }
        return JSONObject().put("format", "noop-illness-1").put("episodes", eps).put("signs", sg).toString(2)
    }

    /** Add everything in an exported file that is not already here. Returns how many illnesses were read. */
    fun importJson(text: String): Int {
        val root = JSONObject(text)
        require(root.optString("format") == "noop-illness-1") { "Not an illness export" }
        val eps = root.getJSONArray("episodes")
        for (i in 0 until eps.length()) {
            val o = eps.getJSONObject(i)
            val symptoms = o.optJSONArray("symptoms")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            add(o.getLong("start"), if (o.isNull("end")) null else o.getLong("end"), symptoms)
        }
        val sg = root.optJSONArray("signs")
        if (sg != null) {
            for (i in 0 until sg.length()) {
                val o = sg.getJSONObject(i)
                if (o.isNull("response")) recordSign(o.getLong("day"), o.getString("kind"))
                else answerSign(o.getLong("day"), o.getString("kind"), o.getString("response"))
            }
        }
        return eps.length()
    }

    companion object {
        @Volatile private var instance: IllnessStore? = null

        fun get(context: Context): IllnessStore =
            instance ?: synchronized(this) { instance ?: IllnessStore(context).also { instance = it } }
    }
}
