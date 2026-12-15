package com.voxen.app.audio

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

object WavCodec {
    const val SAMPLE_RATE_16K = 16_000
    const val CHANNELS_MONO = 1
    const val BITS_PER_SAMPLE = 16
    const val BYTES_PER_SAMPLE = 2
    const val HEADER_BYTES = 44

    fun buildHeader(
        pcmDataLength: Long,
        sampleRate: Int = SAMPLE_RATE_16K,
        channels: Int = CHANNELS_MONO,
        bitsPerSample: Int = BITS_PER_SAMPLE,
    ): ByteArray {
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = channels * (bitsPerSample / 8)
        val totalDataLen = pcmDataLength + HEADER_BYTES - 8
        return ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalDataLen.toInt())
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmDataLength.toInt())
        }.array()
    }

    fun writeHeaderInPlace(file: File, pcmDataLength: Long) {
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0)
            raf.write(buildHeader(pcmDataLength))
        }
    }

    /**
     * 轻量线性插值重采样（16kHz PCM16 LE → 24kHz PCM16 LE，比例 2:3），
     * 供 OpenAI Realtime API 使用，避免引入额外原生重采样库。
     */
    fun resample16kTo24k(pcm16k: ByteArray, length: Int = pcm16k.size): ByteArray {
        val sampleCount = length / 2
        if (sampleCount <= 1) return pcm16k.copyOf(length)
        val outSamples = (sampleCount * 3) / 2
        val out = ByteArray(outSamples * 2)
        val inBuf = ByteBuffer.wrap(pcm16k, 0, sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN)
        val samples = ShortArray(sampleCount) { inBuf.short }
        val outBuf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until outSamples) {
            val srcPos = (i * 2.0) / 3.0
            val idx0 = srcPos.toInt().coerceIn(0, sampleCount - 1)
            val idx1 = (idx0 + 1).coerceAtMost(sampleCount - 1)
            val frac = srcPos - idx0
            val interpolated = (samples[idx0] * (1.0 - frac) + samples[idx1] * frac)
                .toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
            outBuf.putShort(interpolated)
        }
        return out
    }
}
