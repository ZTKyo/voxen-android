package com.voxen.app.core.storage

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 本地失败/可重试录音的私有缓存仓库。
 * 仅操作应用内部 filesDir/retained_audio 目录，不污染公共存储，也不触发媒体库扫描。
 */
class RetainedAudioStore(context: Context) {

    private val directory = File(context.applicationContext.filesDir, DIRECTORY_NAME)

    suspend fun retain(sourceWav: File): String? = withContext(Dispatchers.IO) {
        if (!sourceWav.exists() || sourceWav.length() <= 44L) return@withContext null
        if (owns(sourceWav)) return@withContext sourceWav.absolutePath
        runCatching {
            if (!directory.exists()) directory.mkdirs()
            val target = File(directory, "voxen_${System.currentTimeMillis()}.wav")
            sourceWav.copyTo(target, overwrite = true)
            target.absolutePath
        }.getOrNull()
    }

    suspend fun delete(path: String?) = withContext(Dispatchers.IO) {
        if (path.isNullOrBlank()) return@withContext
        val file = File(path)
        if (owns(file) && file.exists()) {
            file.delete()
        }
    }

    suspend fun pruneExcept(keptPaths: Set<String>) = withContext(Dispatchers.IO) {
        val canonicalKept = keptPaths.mapNotNull { runCatching { File(it).canonicalPath }.getOrNull() }.toSet()
        directory.listFiles()?.forEach { file ->
            val path = runCatching { file.canonicalPath }.getOrNull()
            if (file.isFile && path != null && path !in canonicalKept) {
                file.delete()
            }
        }
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        directory.listFiles()?.forEach { if (it.isFile) it.delete() }
    }

    private fun owns(file: File): Boolean = runCatching {
        file.canonicalFile.parentFile == directory.canonicalFile
    }.getOrDefault(false)

    companion object {
        private const val DIRECTORY_NAME = "retained_audio"
    }
}
