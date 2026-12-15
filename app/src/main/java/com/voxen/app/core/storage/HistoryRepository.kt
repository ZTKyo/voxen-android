package com.voxen.app.core.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.voxen.app.core.model.DictationRecord
import com.voxen.app.core.model.RecordStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * 轻量 SQLite WAL 历史记录库（v2 新增 6 阶段精准计时字段，无缝原地升级旧表）。
 */
class HistoryRepository(
    context: Context,
    private val audioStore: RetainedAudioStore,
) {
    private val dbHelper = HistoryDbHelper(context.applicationContext)
    private val _records = MutableStateFlow<List<DictationRecord>>(emptyList())
    val records: StateFlow<List<DictationRecord>> = _records.asStateFlow()

    private val _lastSuccessText = MutableStateFlow("")
    val lastSuccessText: StateFlow<String> = _lastSuccessText.asStateFlow()

    suspend fun refresh() = withContext(Dispatchers.IO) {
        val all = runCatching { queryAll() }.getOrDefault(emptyList())
        _records.value = all
        _lastSuccessText.value = all.firstOrNull { it.status == RecordStatus.SUCCESS && it.displayText.isNotBlank() }
            ?.displayText.orEmpty()
    }

    suspend fun insert(record: DictationRecord, maxItems: Int = 100): Long = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        val id = db.insert(TABLE_NAME, null, record.toContentValues())
        trimToLimit(db, maxItems.coerceAtLeast(10))
        refresh()
        id
    }

    suspend fun updateRecord(record: DictationRecord) = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        db.update(TABLE_NAME, record.toContentValues(), "$COL_ID = ?", arrayOf(record.id.toString()))
        refresh()
    }

    suspend fun getById(id: Long): DictationRecord? = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase
        db.query(TABLE_NAME, null, "$COL_ID = ?", arrayOf(id.toString()), null, null, null).use { cursor ->
            if (cursor.moveToFirst()) cursor.toRecord() else null
        }
    }

    suspend fun deleteById(id: Long) = withContext(Dispatchers.IO) {
        val existing = getById(id)
        dbHelper.writableDatabase.delete(TABLE_NAME, "$COL_ID = ?", arrayOf(id.toString()))
        audioStore.delete(existing?.audioPath)
        refresh()
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        dbHelper.writableDatabase.delete(TABLE_NAME, null, null)
        audioStore.clearAll()
        refresh()
    }

    fun todayCharCount(list: List<DictationRecord> = _records.value): Int {
        val cal = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val startOfDay = cal.timeInMillis
        return list.asSequence()
            .filter { it.status == RecordStatus.SUCCESS && it.createdAtMs >= startOfDay }
            .sumOf { it.displayText.length }
    }

    private fun queryAll(): List<DictationRecord> {
        val result = mutableListOf<DictationRecord>()
        // 使用 writableDatabase 确保 v1→v2 迁移始终在可写句柄下平滑完成
        val db = dbHelper.writableDatabase
        db.query(TABLE_NAME, null, null, null, null, null, "$COL_CREATED_AT DESC").use { cursor ->
            while (cursor.moveToNext()) {
                runCatching { cursor.toRecord() }.getOrNull()?.let { result += it }
            }
        }
        return result
    }

    private suspend fun trimToLimit(db: SQLiteDatabase, maxItems: Int) {
        val idsToKeep = mutableListOf<Long>()
        val keptAudio = mutableSetOf<String>()
        db.query(TABLE_NAME, arrayOf(COL_ID, COL_AUDIO_PATH), null, null, null, null, "$COL_CREATED_AT DESC").use { c ->
            var idx = 0
            while (c.moveToNext()) {
                if (idx < maxItems) {
                    idsToKeep += c.getLong(0)
                    c.getString(1)?.takeIf { it.isNotBlank() }?.let { keptAudio += it }
                }
                idx++
            }
        }
        if (idsToKeep.isNotEmpty()) {
            val placeholders = idsToKeep.joinToString(",")
            db.execSQL("DELETE FROM $TABLE_NAME WHERE $COL_ID NOT IN ($placeholders)")
        }
        audioStore.pruneExcept(keptAudio)
    }

    private fun DictationRecord.toContentValues(): ContentValues = ContentValues().apply {
        put(COL_CREATED_AT, createdAtMs)
        put(COL_MODE_ID, modeId)
        put(COL_MODE_NAME, modeName)
        put(COL_RAW_TEXT, rawText)
        put(COL_FINAL_TEXT, finalText)
        put(COL_SOURCE_PKG, sourcePackage)
        put(COL_SOURCE_APP, sourceAppLabel)
        put(COL_DURATION_MS, durationMs)
        put(COL_STOP_MS, stopCaptureMs)
        put(COL_ENCODE_MS, encodeMs)
        put(COL_ASR_MS, asrLatencyMs)
        put(COL_LLM_MS, llmLatencyMs)
        put(COL_INSERT_MS, insertLatencyMs)
        put(COL_TOTAL_WAIT_MS, totalWaitMs)
        put(COL_ASR_ENGINE, asrEngineLabel)
        put(COL_STATUS, status.name)
        put(COL_ERROR, errorMessage)
        put(COL_AUDIO_PATH, audioPath)
    }

    private fun android.database.Cursor.toRecord(): DictationRecord = DictationRecord(
        id = getLongSafe(COL_ID),
        createdAtMs = getLongSafe(COL_CREATED_AT),
        modeId = getStringSafe(COL_MODE_ID),
        modeName = getStringSafe(COL_MODE_NAME),
        rawText = getStringSafe(COL_RAW_TEXT),
        finalText = getStringSafe(COL_FINAL_TEXT),
        sourcePackage = getStringSafe(COL_SOURCE_PKG),
        sourceAppLabel = getStringSafe(COL_SOURCE_APP),
        durationMs = getLongSafe(COL_DURATION_MS),
        stopCaptureMs = getLongSafe(COL_STOP_MS),
        encodeMs = getLongSafe(COL_ENCODE_MS),
        asrLatencyMs = getLongSafe(COL_ASR_MS),
        llmLatencyMs = getLongSafe(COL_LLM_MS),
        insertLatencyMs = getLongSafe(COL_INSERT_MS),
        totalWaitMs = getLongSafe(COL_TOTAL_WAIT_MS),
        asrEngineLabel = getStringSafe(COL_ASR_ENGINE),
        status = runCatching { RecordStatus.valueOf(getStringSafe(COL_STATUS)) }
            .getOrDefault(RecordStatus.SUCCESS),
        errorMessage = getStringSafe(COL_ERROR),
        audioPath = getNullableStringSafe(COL_AUDIO_PATH),
    )

    private fun android.database.Cursor.getLongSafe(col: String): Long {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getLong(idx) else 0L
    }

    private fun android.database.Cursor.getStringSafe(col: String): String {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getString(idx).orEmpty() else ""
    }

    private fun android.database.Cursor.getNullableStringSafe(col: String): String? {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getString(idx) else null
    }

    private class HistoryDbHelper(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {
        override fun onConfigure(db: SQLiteDatabase) {
            super.onConfigure(db)
            db.enableWriteAheadLogging()
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE $TABLE_NAME (
                    $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                    $COL_CREATED_AT INTEGER NOT NULL,
                    $COL_MODE_ID TEXT NOT NULL,
                    $COL_MODE_NAME TEXT NOT NULL,
                    $COL_RAW_TEXT TEXT NOT NULL,
                    $COL_FINAL_TEXT TEXT NOT NULL,
                    $COL_SOURCE_PKG TEXT NOT NULL,
                    $COL_SOURCE_APP TEXT NOT NULL,
                    $COL_DURATION_MS INTEGER NOT NULL,
                    $COL_STOP_MS INTEGER NOT NULL DEFAULT 0,
                    $COL_ENCODE_MS INTEGER NOT NULL DEFAULT 0,
                    $COL_ASR_MS INTEGER NOT NULL,
                    $COL_LLM_MS INTEGER NOT NULL,
                    $COL_INSERT_MS INTEGER NOT NULL DEFAULT 0,
                    $COL_TOTAL_WAIT_MS INTEGER NOT NULL DEFAULT 0,
                    $COL_ASR_ENGINE TEXT NOT NULL DEFAULT '',
                    $COL_STATUS TEXT NOT NULL,
                    $COL_ERROR TEXT NOT NULL,
                    $COL_AUDIO_PATH TEXT
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX idx_voxen_history_time ON $TABLE_NAME ($COL_CREATED_AT DESC)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                val existingCols = mutableSetOf<String>()
                db.rawQuery("PRAGMA table_info($TABLE_NAME)", null).use { c ->
                    val nameIdx = c.getColumnIndex("name")
                    while (c.moveToNext()) {
                        if (nameIdx >= 0) existingCols += c.getString(nameIdx)
                    }
                }
                val columnsToAdd = listOf(
                    COL_STOP_MS to "INTEGER NOT NULL DEFAULT 0",
                    COL_ENCODE_MS to "INTEGER NOT NULL DEFAULT 0",
                    COL_INSERT_MS to "INTEGER NOT NULL DEFAULT 0",
                    COL_TOTAL_WAIT_MS to "INTEGER NOT NULL DEFAULT 0",
                    COL_ASR_ENGINE to "TEXT NOT NULL DEFAULT ''",
                )
                columnsToAdd.forEach { (col, def) ->
                    if (col !in existingCols) {
                        db.execSQL("ALTER TABLE $TABLE_NAME ADD COLUMN $col $def")
                    }
                }
            }
        }
    }

    companion object {
        private const val DB_NAME = "voxen_history.db"
        private const val DB_VERSION = 2
        private const val TABLE_NAME = "dictation_history"

        private const val COL_ID = "id"
        private const val COL_CREATED_AT = "created_at"
        private const val COL_MODE_ID = "mode_id"
        private const val COL_MODE_NAME = "mode_name"
        private const val COL_RAW_TEXT = "raw_text"
        private const val COL_FINAL_TEXT = "final_text"
        private const val COL_SOURCE_PKG = "source_package"
        private const val COL_SOURCE_APP = "source_app"
        private const val COL_DURATION_MS = "duration_ms"
        private const val COL_STOP_MS = "stop_ms"
        private const val COL_ENCODE_MS = "encode_ms"
        private const val COL_ASR_MS = "asr_ms"
        private const val COL_LLM_MS = "llm_ms"
        private const val COL_INSERT_MS = "insert_ms"
        private const val COL_TOTAL_WAIT_MS = "total_wait_ms"
        private const val COL_ASR_ENGINE = "asr_engine"
        private const val COL_STATUS = "status"
        private const val COL_ERROR = "error_message"
        private const val COL_AUDIO_PATH = "audio_path"
    }
}
