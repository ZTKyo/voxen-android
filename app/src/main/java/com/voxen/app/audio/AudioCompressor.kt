package com.voxen.app.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.FileInputStream

/**
 * 利用安卓原生硬件编码器将 16kHz PCM16 WAV 压缩为 32kbps AAC-LC（.m4a），
 * 音频上传体积可缩减 ~88%（15 秒从 468KB 降至 ~58KB），大幅降低批处理 HTTP 上传耗时。
 * 任何编码器不兼容时自动无感回退原始 WAV，保证 100% 稳定。
 */
object AudioCompressor {

    data class EncodedUpload(
        val file: File,
        val mimeType: String,
        val isTempCompressed: Boolean,
    )

    fun compressWavToM4aOrFallback(wavFile: File, cacheDir: File): EncodedUpload {
        if (!wavFile.exists() || wavFile.length() <= WavCodec.HEADER_BYTES) {
            return EncodedUpload(wavFile, "audio/wav", false)
        }
        val outFile = File(cacheDir, "voxen_up_${System.currentTimeMillis()}.m4a")
        return try {
            encodeWavToM4a(wavFile, outFile)
            if (outFile.exists() && outFile.length() > 512L && outFile.length() < wavFile.length()) {
                EncodedUpload(outFile, "audio/mp4", true)
            } else {
                outFile.delete()
                EncodedUpload(wavFile, "audio/wav", false)
            }
        } catch (_: Throwable) {
            runCatching { outFile.delete() }
            EncodedUpload(wavFile, "audio/wav", false)
        }
    }

    private fun encodeWavToM4a(wavFile: File, outFile: File) {
        val sampleRate = WavCodec.SAMPLE_RATE_16K
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 32_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        var trackIndex = -1

        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            FileInputStream(wavFile).use { fis ->
                var skipped = 0L
                while (skipped < WavCodec.HEADER_BYTES) {
                    val s = fis.skip(WavCodec.HEADER_BYTES - skipped)
                    if (s <= 0) break
                    skipped += s
                }

                val readBuf = ByteArray(4_096)
                val bufferInfo = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var totalSamplesRead = 0L

                while (!outputDone) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000L)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            inBuf.clear()
                            val toRead = minOf(readBuf.size, inBuf.remaining())
                            val read = fis.read(readBuf, 0, toRead)
                            if (read <= 0) {
                                val ptsUs = (totalSamplesRead * 1_000_000L) / sampleRate
                                codec.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                inBuf.put(readBuf, 0, read)
                                val ptsUs = (totalSamplesRead * 1_000_000L) / sampleRate
                                totalSamplesRead += (read / 2)
                                codec.queueInputBuffer(inIdx, 0, read, ptsUs, 0)
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            trackIndex = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)!!
                            if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                                bufferInfo.size = 0
                            }
                            if (bufferInfo.size > 0 && muxerStarted) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                muxer.writeSampleData(trackIndex, outBuf, bufferInfo)
                            }
                            val eos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            codec.releaseOutputBuffer(outIdx, false)
                            if (eos) outputDone = true
                        }
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }
}
