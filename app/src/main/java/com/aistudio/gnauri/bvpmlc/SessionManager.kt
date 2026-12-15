package com.aistudio.gnauri.bvpmlc

import android.content.Context
import androidx.core.net.toUri
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import androidx.core.util.AtomicFile
import java.io.File

/**
 * Manages persistence of the last played session using SharedPreferences.
 * Stores global settings and external WAV URI references in SharedPreferences. The schedule JSON
 * lives in its own file ([SCHEDULE_FILE]) and is only rewritten when it changes: a long schedule
 * can be megabytes, and SharedPreferences rewrites its whole file on every commit (e.g. each
 * volume-slider step).
 */
object SessionManager {
    private const val PREFS_NAME = "gnauri_session"
    private const val KEY_LAST_SCHEDULE = "last_schedule_json"
    private const val KEY_WAV_URIS = "wav_uris"
    private const val KEY_MASTER_VOLUME = "master_volume"
    private const val KEY_FADE_OUT_30S = "fade_out_30s"
    private const val KEY_CURRENT_FILENAME = "current_filename"
    private const val KEY_CH_L = "ch_l"
    private const val KEY_CH_R = "ch_r"
    private const val SCHEDULE_FILE = "last_schedule.json"

    /** Last schedule string written to [SCHEDULE_FILE] (skip identical rewrites). */
    @Volatile private var lastWrittenSchedule: String? = null

    private fun scheduleFile(context: Context) = File(context.filesDir, SCHEDULE_FILE)

    /** Atomic write (AtomicFile keeps the previous copy until the new one is complete). */
    private fun writeSchedule(context: Context, json: String?) {
        if (json == null || json === lastWrittenSchedule || json == lastWrittenSchedule) return
        val af = AtomicFile(scheduleFile(context))
        var out: java.io.FileOutputStream? = null
        try {
            out = af.startWrite()
            out.write(json.toByteArray(Charsets.UTF_8))
            af.finishWrite(out)
            lastWrittenSchedule = json // only after a successful write
        } catch (e: Exception) {
            if (out != null) af.failWrite(out)
            e.printStackTrace()
        }
    }

    private fun readSchedule(context: Context): String? {
        val af = AtomicFile(scheduleFile(context))
        return try {
            String(af.readFully(), Charsets.UTF_8).also { lastWrittenSchedule = it }
        } catch (e: Exception) { null } // FileNotFoundException when nothing saved yet
    }

    private val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
    private val uriMapType = Types.newParameterizedType(Map::class.java, String::class.java, String::class.java)
    private val uriMapAdapter = moshi.adapter<Map<String, String>>(uriMapType)

    @Synchronized
    fun saveSession(
        context: Context,
        scheduleJson: String?,
        masterVolume: Double,
        fadeOut30s: Boolean,
        filename: String?,
        chL: Double,
        chR: Double
    ) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val uris = WavRegistry.getUris().mapValues { it.value.toString() }
        val urisJson = uriMapAdapter.toJson(uris)

        writeSchedule(context, scheduleJson)
        prefs.edit().apply {
            // legacy location (≤ v2.4.7); drop it only once the schedule file exists
            if (lastWrittenSchedule != null && scheduleFile(context).exists()) remove(KEY_LAST_SCHEDULE)
            putString(KEY_WAV_URIS, urisJson)
            putFloat(KEY_MASTER_VOLUME, masterVolume.toFloat())
            putBoolean(KEY_FADE_OUT_30S, fadeOut30s)
            putString(KEY_CURRENT_FILENAME, filename)
            putFloat(KEY_CH_L, chL.toFloat())
            putFloat(KEY_CH_R, chR.toFloat())
            commit()
        }
    }

    fun restoreWavs(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val urisJson = prefs.getString(KEY_WAV_URIS, null) ?: return
        try {
            val urisStr = uriMapAdapter.fromJson(urisJson) ?: return
            val uris = urisStr.mapValues { it.value.toUri() }
            WavRegistry.registerAll(context, uris)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    data class SessionData(
        val schedule: String?,
        val masterVolume: Double,
        val fadeOut30s: Boolean,
        val filename: String?,
        val chL: Double,
        val chR: Double
    )

    @Synchronized
    fun getSessionData(context: Context): SessionData? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val schedule = readSchedule(context)
            ?: prefs.getString(KEY_LAST_SCHEDULE, null) // migrate sessions saved by ≤ v2.4.7
            ?: return null
        return SessionData(
            schedule = schedule,
            masterVolume = prefs.getFloat(KEY_MASTER_VOLUME, 1.0f).toDouble(),
            fadeOut30s = prefs.getBoolean(KEY_FADE_OUT_30S, false),
            filename = prefs.getString(KEY_CURRENT_FILENAME, null),
            chL = prefs.getFloat(KEY_CH_L, 1.0f).toDouble(),
            chR = prefs.getFloat(KEY_CH_R, 1.0f).toDouble()
        )
    }

    fun getLastSession(context: Context): String? {
        val data = getSessionData(context) ?: return null

        // Return a combined JSON for the JS bridge
        val map = mapOf<String, Any?>(
            "schedule" to data.schedule,
            "masterVolume" to data.masterVolume,
            "fadeOut30s" to data.fadeOut30s,
            "filename" to data.filename,
            "chL" to data.chL,
            "chR" to data.chR
        )
        val type = Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
        return moshi.adapter<Map<String, Any?>>(type).toJson(map)
    }
}
