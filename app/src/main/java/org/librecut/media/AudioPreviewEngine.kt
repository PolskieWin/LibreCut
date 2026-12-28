package org.librecut.media

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import org.librecut.nativecore.NativeCore
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

/**
 * Memory-safe streaming audio analyzer.
 * Computes waveform peaks into a tiny primitive FloatArray across the full clip duration
 * and keeps downsampled mono beat-detection samples strictly under 2 MB (no boxed Float OOMs).
 */
object AudioAnalysisEngine {
    suspend fun analyzeClipAudio(sourcePath: String, buckets: Int = 96): Pair<List<Float>, List<Long>> =
        withContext(Dispatchers.Default) {
            if (sourcePath.isBlank() || buckets <= 0) return@withContext emptyList<Float>() to emptyList()
            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            try {
                extractor.setDataSource(sourcePath)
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
                if (trackIndex < 0 || format == null) return@withContext emptyList<Float>() to emptyList()

                extractor.selectTrack(trackIndex)
                val mime = format.getString(MediaFormat.KEY_MIME)!!
                val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    format.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(100_000L)
                } else {
                    60_000_000L
                }
                var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
                var isFloatPcm = format.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                    format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT

                val peakBuckets = FloatArray(buckets)
                // Downsample mono signal at ~4 kHz for compact beat detection (max ~120s = 480k floats = ~1.9 MB).
                val targetBeatRate = 4000
                val estSec = (durationUs / 1_000_000L).toInt().coerceIn(2, 120)
                val maxBeatSamples = targetBeatRate * estSec
                val beatBuf = FloatArray(maxBeatSamples)
                var beatLen = 0
                var decimateStep = (sampleRate / targetBeatRate).coerceAtLeast(1)
                var frameCounter = 0L

                codec = MediaCodec.createDecoderByType(mime)
                codec.configure(format, null, null, 0)
                codec.start()

                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var stalledLoops = 0

                while (!outputDone && stalledLoops < 200) {
                    coroutineContext.ensureActive()
                    var progressed = false

                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(4000)
                        if (inIdx >= 0) {
                            progressed = true
                            val buf = codec.getInputBuffer(inIdx)!!
                            val size = extractor.readSampleData(buf, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(info, 4000)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            progressed = true
                            val outFmt = codec.outputFormat
                            channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                            sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
                            isFloatPcm = outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                                outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                            decimateStep = (sampleRate / targetBeatRate).coerceAtLeast(1)
                        }
                        outIdx >= 0 -> {
                            progressed = true
                            val raw = codec.getOutputBuffer(outIdx)!!
                            if (info.size > 0) {
                                raw.position(info.offset)
                                raw.limit(info.offset + info.size)
                                val ordered = raw.order(ByteOrder.LITTLE_ENDIAN)
                                val bucketIdx = (((info.presentationTimeUs.coerceAtLeast(0L).toDouble() / durationUs.toDouble()) * buckets)
                                    .toInt()).coerceIn(0, buckets - 1)
                                var localMax = peakBuckets[bucketIdx]

                                if (isFloatPcm) {
                                    val floats = ordered.asFloatBuffer()
                                    val frames = floats.remaining() / channels
                                    val bufDurUs = frames.toDouble() * 1_000_000.0 / sampleRate.toDouble()
                                    for (f in 0 until frames) {
                                        var mono = 0f
                                        for (c in 0 until channels) mono += floats.get(f * channels + c)
                                        mono /= channels
                                        val a = abs(mono)
                                        val tUs = info.presentationTimeUs.coerceAtLeast(0L).toDouble() + (f.toDouble() / frames.coerceAtLeast(1)) * bufDurUs
                                        val bi = ((tUs / durationUs.toDouble()) * buckets).toInt().coerceIn(0, buckets - 1)
                                        if (a > peakBuckets[bi]) peakBuckets[bi] = a
                                        if (beatLen < maxBeatSamples && frameCounter % decimateStep == 0L) {
                                            beatBuf[beatLen++] = mono
                                        }
                                        frameCounter++
                                    }
                                } else {
                                    val shorts = ordered.asShortBuffer()
                                    val frames = shorts.remaining() / channels
                                    val bufDurUs = frames.toDouble() * 1_000_000.0 / sampleRate.toDouble()
                                    for (f in 0 until frames) {
                                        var mono = 0f
                                        for (c in 0 until channels) mono += shorts.get(f * channels + c) / 32768f
                                        mono /= channels
                                        val a = abs(mono)
                                        val tUs = info.presentationTimeUs.coerceAtLeast(0L).toDouble() + (f.toDouble() / frames.coerceAtLeast(1)) * bufDurUs
                                        val bi = ((tUs / durationUs.toDouble()) * buckets).toInt().coerceIn(0, buckets - 1)
                                        if (a > peakBuckets[bi]) peakBuckets[bi] = a
                                        if (beatLen < maxBeatSamples && frameCounter % decimateStep == 0L) {
                                            beatBuf[beatLen++] = mono
                                        }
                                        frameCounter++
                                    }
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                        }
                    }
                    stalledLoops = if (progressed) 0 else stalledLoops + 1
                }

                val maxPeak = peakBuckets.maxOrNull()?.coerceAtLeast(1e-4f) ?: 1f
                val normalized = peakBuckets.map { (it / maxPeak).coerceIn(0f, 1f) }
                val beats = if (NativeCore.isLoaded && beatLen > 256) {
                    val trimmed = beatBuf.copyOf(beatLen)
                    runCatching {
                        NativeCore.json.decodeFromString<List<Long>>(
                            NativeCore.detectBeats(trimmed, 1, sampleRate / decimateStep),
                        )
                    }.getOrDefault(emptyList())
                } else {
                    emptyList()
                }
                normalized to beats
            } catch (_: Throwable) {
                emptyList<Float>() to emptyList()
            } finally {
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
                runCatching { extractor.release() }
            }
        }
}
