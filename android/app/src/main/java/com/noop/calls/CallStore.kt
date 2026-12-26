package com.noop.calls

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** One recorded call. Heart-rate series are one sample per second; 0 means "no reading". */
internal data class CallSession(
    val id: Long = 0,
    val startMs: Long,
    val endMs: Long,
    /** "phone" for a carrier call, "voip" for WhatsApp / video / any internet call. */
    val kind: String,
    val baselineHr: Int?,
    /** Where [baselineHr] came from: "before" = the minutes before the call (live HR happened to be
     *  streaming); "after" = the settled heart rate once the call was over; null = none. */
    val baselineSource: String? = null,
    val baselineRmssd: Double?,
    val avgHr: Int?,
    /** Average while NOT walking — the figure that reflects the call rather than the steps. */
    val avgHrStill: Int?,
    val peakHr: Int?,
    val callRmssd: Double?,
    val recoverySec: Int?,
    val steps: Int,
    val buzzes: Int,
    val stillSec: Int,
    val hr: List<Int>,
    val walking: List<Int>,
    val post: List<Int>,
) {
    val durationSec: Int get() = ((endMs - startMs) / 1000L).toInt().coerceAtLeast(0)

    /** Heart-rate rise attributable to the call: still-only average minus the pre-call baseline. */
    val riseBpm: Int?
        get() {
            val base = baselineHr ?: return null
            val avg = avgHrStill ?: return null
            return avg - base
        }
}

/**
 * A tiny standalone SQLite file for call sessions. Deliberately NOT part of the main Room database:
 * it needs no schema migration there, so it cannot put the strap history at risk.
 */
internal class CallStore private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "noop_calls.db", null, 2) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE calls (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL, kind TEXT NOT NULL, " +
                "baseline_hr INTEGER, baseline_rmssd REAL, avg_hr INTEGER, avg_hr_still INTEGER, " +
                "peak_hr INTEGER, call_rmssd REAL, recovery_s INTEGER, " +
                "steps INTEGER NOT NULL, buzzes INTEGER NOT NULL, still_s INTEGER NOT NULL, " +
                "hr_csv TEXT, walk_csv TEXT, post_csv TEXT, baseline_src TEXT)"
        )
        db.execSQL("CREATE INDEX idx_calls_start ON calls(start_ms)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v2 adds where the baseline came from. Additive, so earlier calls are kept as they are.
        if (oldVersion < 2) db.execSQL("ALTER TABLE calls ADD COLUMN baseline_src TEXT")
    }

    @Synchronized
    fun insert(s: CallSession): Long {
        val cv = ContentValues().apply {
            put("start_ms", s.startMs)
            put("end_ms", s.endMs)
            put("kind", s.kind)
            put("baseline_hr", s.baselineHr)
            put("baseline_rmssd", s.baselineRmssd)
            put("avg_hr", s.avgHr)
            put("avg_hr_still", s.avgHrStill)
            put("peak_hr", s.peakHr)
            put("call_rmssd", s.callRmssd)
            put("recovery_s", s.recoverySec)
            put("steps", s.steps)
            put("buzzes", s.buzzes)
            put("still_s", s.stillSec)
            put("hr_csv", CallMath.toCsv(s.hr))
            put("walk_csv", CallMath.toCsv(s.walking))
            put("post_csv", CallMath.toCsv(s.post))
            put("baseline_src", s.baselineSource)
        }
        return writableDatabase.insert("calls", null, cv)
    }

    @Synchronized
    fun recent(limit: Int = 100): List<CallSession> {
        val out = ArrayList<CallSession>()
        readableDatabase.rawQuery(
            "SELECT id, start_ms, end_ms, kind, baseline_hr, baseline_rmssd, avg_hr, avg_hr_still, " +
                "peak_hr, call_rmssd, recovery_s, steps, buzzes, still_s, hr_csv, walk_csv, post_csv, " +
                "baseline_src " +
                "FROM calls ORDER BY start_ms DESC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    CallSession(
                        id = c.getLong(0),
                        startMs = c.getLong(1),
                        endMs = c.getLong(2),
                        kind = c.getString(3),
                        baselineHr = if (c.isNull(4)) null else c.getInt(4),
                        baselineRmssd = if (c.isNull(5)) null else c.getDouble(5),
                        avgHr = if (c.isNull(6)) null else c.getInt(6),
                        avgHrStill = if (c.isNull(7)) null else c.getInt(7),
                        peakHr = if (c.isNull(8)) null else c.getInt(8),
                        callRmssd = if (c.isNull(9)) null else c.getDouble(9),
                        recoverySec = if (c.isNull(10)) null else c.getInt(10),
                        steps = c.getInt(11),
                        buzzes = c.getInt(12),
                        stillSec = c.getInt(13),
                        hr = CallMath.fromCsv(if (c.isNull(14)) null else c.getString(14)),
                        walking = CallMath.fromCsv(if (c.isNull(15)) null else c.getString(15)),
                        post = CallMath.fromCsv(if (c.isNull(16)) null else c.getString(16)),
                        baselineSource = if (c.isNull(17)) null else c.getString(17),
                    )
                )
            }
        }
        return out
    }

    @Synchronized
    fun deleteAll() {
        writableDatabase.delete("calls", null, null)
    }

    companion object {
        @Volatile private var instance: CallStore? = null

        fun get(context: Context): CallStore =
            instance ?: synchronized(this) {
                instance ?: CallStore(context).also { instance = it }
            }
    }
}
