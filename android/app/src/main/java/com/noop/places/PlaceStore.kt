package com.noop.places

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.noop.analytics.lab.StayPoints

/**
 * The phone's location trail and the names given to places. A standalone SQLite file, separate from
 * the strap database, so it carries no migration for the shared schema. Nothing here leaves the phone.
 */
class PlaceStore private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "noop_places.db", null, 1) {

    data class Name(val lat: Double, val lon: Double, val name: String, val custom: Boolean)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE fixes (ts INTEGER PRIMARY KEY, lat REAL NOT NULL, lon REAL NOT NULL, acc REAL NOT NULL, steps INTEGER)")
        db.execSQL("CREATE TABLE names (id INTEGER PRIMARY KEY AUTOINCREMENT, lat REAL NOT NULL, lon REAL NOT NULL, name TEXT NOT NULL, custom INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    @Synchronized
    fun addFix(fix: StayPoints.Fix) {
        val v = ContentValues().apply {
            put("ts", fix.ts)
            put("lat", fix.lat)
            put("lon", fix.lon)
            put("acc", fix.accuracyM)
            if (fix.steps != null) put("steps", fix.steps) else putNull("steps")
        }
        writableDatabase.insertWithOnConflict("fixes", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun fixes(from: Long, to: Long): List<StayPoints.Fix> {
        val out = ArrayList<StayPoints.Fix>()
        readableDatabase.rawQuery(
            "SELECT ts, lat, lon, acc, steps FROM fixes WHERE ts >= ? AND ts <= ? ORDER BY ts",
            arrayOf(from.toString(), to.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    StayPoints.Fix(
                        ts = c.getLong(0), lat = c.getDouble(1), lon = c.getDouble(2),
                        accuracyM = c.getDouble(3), steps = if (c.isNull(4)) null else c.getLong(4),
                    ),
                )
            }
        }
        return out
    }

    @Synchronized
    fun lastFix(): StayPoints.Fix? {
        readableDatabase.rawQuery("SELECT ts, lat, lon, acc, steps FROM fixes ORDER BY ts DESC LIMIT 1", null).use { c ->
            if (!c.moveToFirst()) return null
            return StayPoints.Fix(c.getLong(0), c.getDouble(1), c.getDouble(2), c.getDouble(3), if (c.isNull(4)) null else c.getLong(4))
        }
    }

    @Synchronized
    fun names(): List<Name> {
        val out = ArrayList<Name>()
        readableDatabase.rawQuery("SELECT lat, lon, name, custom FROM names", null).use { c ->
            while (c.moveToNext()) out.add(Name(c.getDouble(0), c.getDouble(1), c.getString(2), c.getInt(3) != 0))
        }
        return out
    }

    /** The stored name for a spot: the nearest one within a place's radius. */
    fun nameNear(lat: Double, lon: Double): Name? =
        names()
            .map { it to StayPoints.distanceM(it.lat, it.lon, lat, lon) }
            .filter { it.second <= StayPoints.PLACE_RADIUS_M }
            .minByOrNull { it.second }?.first

    /** Name a spot, replacing whatever name it had. */
    @Synchronized
    fun setName(lat: Double, lon: Double, name: String, custom: Boolean) {
        val db = writableDatabase
        db.rawQuery("SELECT id, lat, lon FROM names", null).use { c ->
            while (c.moveToNext()) {
                if (StayPoints.distanceM(c.getDouble(1), c.getDouble(2), lat, lon) <= StayPoints.PLACE_RADIUS_M) {
                    db.delete("names", "id = ?", arrayOf(c.getLong(0).toString()))
                }
            }
        }
        val v = ContentValues().apply {
            put("lat", lat); put("lon", lon); put("name", name); put("custom", if (custom) 1 else 0)
        }
        db.insert("names", null, v)
    }

    companion object {
        @Volatile private var instance: PlaceStore? = null

        fun get(context: Context): PlaceStore =
            instance ?: synchronized(this) { instance ?: PlaceStore(context).also { instance = it } }
    }
}
