package com.voxen.app.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.annotation.RequiresPermission
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/**
 * 16kHz / 单声道 / 16-bit PCM 录音引擎：
 * - 一边写入本地临时 WAV（保证流式异常或网络中断时零丢录音、可一键重试），
 * - 一边以 ~50ms 低延迟分块回调给真流式 ASR 与悬浮球实时 5 柱声波。
 * - 具备蓝牙路由首帧纯零静音过滤与独立有界清理线程，避免驱动卡顿锁死主线程。
 */
class AudioCaptureEngine(private val context: Context) {

    data class CaptureResult(
        val wavFile: File,
        val pcmBytes: Long,
        val durationMs: Long,
        val hasSpeech: Boolean,
    )

    sealed interface StopOutcome {
        data class Completed(val result: CaptureResult) : StopOutcome
        data class Failed(val error: Throwable, val hardwareReleased: Boolean) : StopOutcome
        data object TimedOut : StopOutcome
    }

    private val levelNormalizer = AudioLevelNormalizer()

    @Volatile
    private var activeSession: Session? = null

    fun isRecording(): Boolean = activeSession != null

    @SuppressLint("MissingPermission")
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun start(
        onLevel: (Float) -> Unit,
        onPcmChunk: (ByteArray, Int) -> Unit,
        onLive: () -> Unit,
        onError: (Throwable) -> Unit,
    ) {
        check(activeSession == null) { "录音已在运行中" }

        val minBuf = AudioRecord.getMinBufferSize(
            WavCodec.SAMPLE_RATE_16K,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf == AudioRecord.ERROR || minBuf == AudioRecord.ERROR_BAD_VALUE) {
            throw IOException("当前设备不支持 16kHz 麦克风录音")
        }
        val bufferSize = maxOf(minBuf * 2, MIN_BUFFER_BYTES)

        val audioRecord = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            WavCodec.SAMPLE_RATE_16K,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize,
        )
        if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
            audioRecord.release()
            throw IOException("麦克风初始化失败")
        }

        val tempWav = File.createTempFile("voxen_cap_", ".wav", context.cacheDir)
        try {
            FileOutputStream(tempWav).use { it.write(ByteArray(WavCodec.HEADER_BYTES)) }
            audioRecord.startRecording()
            if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IOException("麦克风可能正被其他应用占用")
            }
        } catch (e: Exception) {
            tempWav.delete()
            runCatching { audioRecord.release() }
            throw e
        }

        levelNormalizer.reset()
        val session = Session(
            record = audioRecord,
            wavFile = tempWav,
            startedAtMs = System.currentTimeMillis(),
        )
        activeSession = session

        thread(name = "voxen-audio-capture", isDaemon = true) {
            val chunk = ByteArray(CHUNK_BYTES)
            var isLive = false
            var droppedSilenceBytes = 0
            try {
                FileOutputStream(session.wavFile, true).use { fos ->
                    while (session.running) {
                        val read = session.record.read(chunk, 0, chunk.size)
                        if (read > 0) {
                            if (!isLive) {
                                // 过滤蓝牙耳机刚建立通道时的纯零帧
                                if (SpeechActivityDetector.isDigitalSilence(chunk, read) &&
                                    droppedSilenceBytes < MAX_LEADING_SILENCE_BYTES
                                ) {
                                    droppedSilenceBytes += read
                                    continue
                                }
                                isLive = true
                                runCatching { onLive() }
                            }
                            fos.write(chunk, 0, read)
                            session.pcmBytesWritten += read
                            val rms = SpeechActivityDetector.computeRms(chunk, read)
                            session.frameRms.add(rms)
                            runCatching { onLevel(levelNormalizer.normalize(rms)) }
                            runCatching { onPcmChunk(chunk, read) }
                        } else if (read < 0) {
                            if (session.stopping) break
                            throw IOException("音频采集读取异常（错误码 $read）")
                        }
                    }
                }
            } catch (e: Throwable) {
                session.failure = e
                session.running = false
                runCatching { onError(e) }
            } finally {
                session.workerDone.countDown()
            }
        }
    }

    suspend fun stop(timeoutMs: Long = STOP_TIMEOUT_MS): StopOutcome? {
        val session = activeSession ?: return null
        val deferred = synchronized(session) {
            session.stopping = true
            session.running = false
            if (!session.cleanupStarted) {
                session.cleanupStarted = true
                thread(name = "voxen-audio-cleanup", isDaemon = true) {
                    finishCleanup(session)
                }
            }
            session.cleanupDeferred
        }
        return withTimeoutOrNull(timeoutMs) { deferred.await() } ?: StopOutcome.TimedOut
    }

    private fun finishCleanup(session: Session) {
        var stopError: Throwable? = null
        var hardwareReleased = false
        val outcome = try {
            try {
                if (session.record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    session.record.stop()
                }
            } catch (e: Throwable) {
                stopError = e
            }
            awaitUninterruptibly(session.workerDone)
            session.record.release()
            hardwareReleased = true

            when {
                stopError != null -> {
                    session.wavFile.delete()
                    StopOutcome.Failed(stopError, hardwareReleased = true)
                }
                session.failure != null -> {
                    session.wavFile.delete()
                    StopOutcome.Failed(session.failure!!, hardwareReleased = true)
                }
                else -> {
                    WavCodec.writeHeaderInPlace(session.wavFile, session.pcmBytesWritten)
                    val durationMs = (session.pcmBytesWritten * 1000L) /
                        (WavCodec.SAMPLE_RATE_16K * WavCodec.BYTES_PER_SAMPLE)
                    val hasSpeech = SpeechActivityDetector.containsSpeech(session.frameRms)
                    StopOutcome.Completed(
                        CaptureResult(
                            wavFile = session.wavFile,
                            pcmBytes = session.pcmBytesWritten,
                            durationMs = durationMs.coerceAtLeast(System.currentTimeMillis() - session.startedAtMs),
                            hasSpeech = hasSpeech,
                        )
                    )
                }
            }
        } catch (e: Throwable) {
            runCatching { session.wavFile.delete() }
            StopOutcome.Failed(e, hardwareReleased = hardwareReleased)
        } finally {
            synchronized(this) {
                if (activeSession === session) {
                    activeSession = null
                }
            }
        }
        session.cleanupDeferred.complete(outcome)
    }

    private fun awaitUninterruptibly(latch: CountDownLatch) {
        var interrupted = false
        while (true) {
            try {
                latch.await()
                break
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    private class Session(
        val record: AudioRecord,
        val wavFile: File,
        val startedAtMs: Long,
        @Volatile var running: Boolean = true,
        @Volatile var stopping: Boolean = false,
        var pcmBytesWritten: Long = 0L,
        val frameRms: MutableList<Float> = ArrayList(256),
        @Volatile var failure: Throwable? = null,
        val workerDone: CountDownLatch = CountDownLatch(1),
        val cleanupDeferred: CompletableDeferred<StopOutcome> = CompletableDeferred(),
        var cleanupStarted: Boolean = false,
    )

    companion object {
        private const val MIN_BUFFER_BYTES = 8_192
        private const val CHUNK_BYTES = 1_600 // 50ms @ 16kHz 16-bit mono
        private const val MAX_LEADING_SILENCE_BYTES = 32_000 // 最多跳过 1 秒首帧纯零
        private const val STOP_TIMEOUT_MS = 2_500L
    }
}
