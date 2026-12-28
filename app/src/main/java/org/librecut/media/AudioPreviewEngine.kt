package org.librecut.media

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import org.librecut.nativecore.NativeCore
import java.nio.ByteOrder

/**
 * Decodes local audio tracks to float PCM and calls Rust DSP for waveform peaks & auto beat markers.
 */
object AudioAnalysisEngine {
    suspend fun analyzeClipAudio(sourcePath: String, buckets: Int = 96): Pair<List<Float>, List<Long>> =
        withContext(Dispatchers.Default) {
            if (sourcePath.isBlank() || !NativeCore.isLoaded) return@withContext emptyList<Float>() to emptyList()
            val pcm = decodeShortPcm(sourcePath, maxSeconds = 45)
            if (pcm.first.isEmpty()) return@withContext emptyList<Float>() to emptyList()
            val (samples, channels, sampleRate) = pcm
            val peaks = runCatching {
                NativeCore.json.decodeFromString<List<Float>>(
                    NativeCore.extractWaveform(samples, channels, buckets),
                )
            }.getOrDefault(emptyList())
            val beats = runCatching {
                NativeCore.json.decodeFromString<List<Long>>(
                    NativeCore.detectBeats(samples, channels, sampleRate),
                )
            }.getOrDefault(emptyList())
            peaks to beats
        }

    private fun decodeShortPcm(path: String, maxSeconds: Int): Triple<FloatArray, Int, Int> {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(path)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    format = f
                    break
                }
            }
            if (trackIndex < 0 || format == null) return Triple(FloatArray(0), 1, 48000)

            extractor.selectTrack(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
            val maxSamples = sampleRate * channels * maxSeconds

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val out = ArrayList<Float>(minOf(maxSamples, sampleRate * channels * 10))
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            while (!outputDone && out.size < maxSamples) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(5000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(buf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 5000)
                if (outIdx >= 0) {
                    val buf = codec.getOutputBuffer(outIdx)!!
                    if (info.size > 0) {
                        val shorts = buf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        while (shorts.hasRemaining() && out.size < maxSamples) {
                            out.add(shorts.get() / 32768f)
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                }
            }
            return Triple(out.toFloatArray(), channels, sampleRate)
        } catch (_: Throwable) {
            return Triple(FloatArray(0), 1, 48000)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }
}
