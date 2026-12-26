package com.droid.smallstudio.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class StudioDatabaseHelper(context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    private val json = Json { ignoreUnknownKeys = true }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE build_history (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                project_name TEXT NOT NULL,
                task_name TEXT NOT NULL,
                success INTEGER NOT NULL,
                duration_ms INTEGER NOT NULL,
                timestamp_ms INTEGER NOT NULL,
                log_output TEXT NOT NULL,
                diagnostics_json TEXT NOT NULL,
                apk_json TEXT
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE kv_store (
                pref_key TEXT PRIMARY KEY,
                pref_value TEXT NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS build_history")
        db.execSQL("DROP TABLE IF EXISTS kv_store")
        onCreate(db)
    }

    fun insertBuildRun(record: BuildRunRecord): Long {
        val values = ContentValues().apply {
            put("project_name", record.projectName)
            put("task_name", record.taskName)
            put("success", if (record.success) 1 else 0)
            put("duration_ms", record.durationMs)
            put("timestamp_ms", record.timestampMs)
            put("log_output", record.logOutput)
            put("diagnostics_json", json.encodeToString(record.diagnostics))
            put("apk_json", record.apk?.let { json.encodeToString(it) })
        }
        return writableDatabase.insert("build_history", null, values)
    }

    fun queryBuildRuns(projectName: String, limit: Int = 20): List<BuildRunRecord> {
        val results = mutableListOf<BuildRunRecord>()
        readableDatabase.query(
            "build_history",
            null,
            "project_name = ?",
            arrayOf(projectName),
            null,
            null,
            "timestamp_ms DESC",
            limit.toString()
        ).use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow("id")
            val projCol = cursor.getColumnIndexOrThrow("project_name")
            val taskCol = cursor.getColumnIndexOrThrow("task_name")
            val succCol = cursor.getColumnIndexOrThrow("success")
            val durCol = cursor.getColumnIndexOrThrow("duration_ms")
            val tsCol = cursor.getColumnIndexOrThrow("timestamp_ms")
            val logCol = cursor.getColumnIndexOrThrow("log_output")
            val diagCol = cursor.getColumnIndexOrThrow("diagnostics_json")
            val apkCol = cursor.getColumnIndexOrThrow("apk_json")

            while (cursor.moveToNext()) {
                val diagStr = cursor.getString(diagCol).orEmpty()
                val apkStr = cursor.getString(apkCol)
                results.add(
                    BuildRunRecord(
                        id = cursor.getLong(idCol),
                        projectName = cursor.getString(projCol),
                        taskName = cursor.getString(taskCol),
                        success = cursor.getInt(succCol) == 1,
                        durationMs = cursor.getLong(durCol),
                        timestampMs = cursor.getLong(tsCol),
                        logOutput = cursor.getString(logCol),
                        diagnostics = if (diagStr.isNotBlank()) {
                            runCatching { json.decodeFromString<List<BuildDiagnostic>>(diagStr) }
                                .getOrDefault(emptyList())
                        } else emptyList(),
                        apk = if (!apkStr.isNullOrBlank()) {
                            runCatching { json.decodeFromString<CompiledApkArtifact>(apkStr) }
                                .getOrNull()
                        } else null
                    )
                )
            }
        }
        return results
    }

    fun putPref(key: String, value: String) {
        val values = ContentValues().apply {
            put("pref_key", key)
            put("pref_value", value)
        }
        writableDatabase.insertWithOnConflict(
            "kv_store",
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun getPref(key: String, defaultValue: String = ""): String {
        readableDatabase.query(
            "kv_store",
            arrayOf("pref_value"),
            "pref_key = ?",
            arrayOf(key),
            null,
            null,
            null
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                return cursor.getString(0) ?: defaultValue
            }
        }
        return defaultValue
    }

    companion object {
        private const val DB_NAME = "small_studio.db"
        private const val DB_VERSION = 1
    }
}
