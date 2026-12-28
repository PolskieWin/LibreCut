package org.librecut.ai

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import org.librecut.nativecore.NativeCore
import org.librecut.nativecore.SrtEntry
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext

/**
 * 100% local Whisper.cpp auto-caption engine.
 * Streams clip audio -> 16 kHz mono float PCM -> native Whisper inference -> timed SRT captions.
 */
object AutoCaptionEngine {
    private const val TARGET_RATE = 16_000
    private const val MAX_SECONDS = 180

    suspend fun generateCaptions(
        context: Context,
        sourcePath: String,
        sourceInUs: Long,
        sourceOutUs: Long,
        language: String = "auto",
        onStatus: (String) -> Unit,
    ): List<SrtEntry> = withContext(Dispatchers.Default) {
        if (!WhisperNative.isLoaded) error("Whisper native engine is unavailable on this device")
        val modelFile = AiModelManager.modelFile(context, AiModelId.WHISPER_TINY)
        if (!AiModelManager.isInstalled(context, AiModelId.WHISPER_TINY)) {
            error("Download the Whisper Tiny model first (31 MB, offline after download)")
        }

        onStatus("Extracting 16 kHz speech audio")
        val pcm16k = decodeTo16kMono(sourcePath, sourceInUs, sourceOutUs)
        if (pcm16k.isEmpty()) error("No audio track found in selected clip")

        onStatus("Transcribing locally with Whisper")
        val rawJson = WhisperNative.transcribePcm16k(modelFile.absolutePath, pcm16k, language)
        runCatching { NativeCore.json.decodeFromString<List<SrtEntry>>(rawJson) }.getOrDefault(emptyList())
    }

    private suspend fun decodeTo16kMono(path: String, inUs: Long, outUs: Long): FloatArray {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(path)
            var aIdx = -1
            var fmt: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                    aIdx = i
                    fmt = f
                    break
                }
            }
            if (aIdx < 0 || fmt == null) return FloatArray(0)
            extractor.selectTrack(aIdx)
            extractor.seekTo(inUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val mime = fmt.getString(MediaFormat.KEY_MIME)!!
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            var sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
            var isFloat = fmt.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                fmt.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT

            val durSec = (((outUs - inUs).coerceAtLeast(500_000L)) / 1_000_000f).coerceAtMost(MAX_SECONDS.toFloat())
            val maxSamples = (durSec * TARGET_RATE).toInt().coerceAtLeast(TARGET_RATE)
            val out = FloatArray(maxSamples)
            var outLen = 0
            var fracPos = 0.0

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(fmt, null, null, 0)
            codec.start()

            val info = MediaCodec.BufferInfo()
            var inDone = false
            var outDone = false
            var stalls = 0

            while (!outDone && outLen < maxSamples && stalls < 200) {
                coroutineContext.ensureActive()
                var progressed = false
                if (!inDone) {
                    val idx = codec.dequeueInputBuffer(4000)
                    if (idx >= 0) {
                        progressed = true
                        val buf = codec.getInputBuffer(idx)!!
                        val read = extractor.readSampleData(buf, 0)
                        val pts = extractor.sampleTime
                        if (read < 0 || pts > outUs) {
                            codec.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inDone = true
                        } else {
                            codec.queueInputBuffer(idx, 0, read, pts, 0)
                            extractor.advance()
                        }
                    }
                }
                val oIdx = codec.dequeueOutputBuffer(info, 4000)
                when {
                    oIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        progressed = true
                        val of = codec.outputFormat
                        channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        sampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
                        isFloat = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    }
                    oIdx >= 0 -> {
                        progressed = true
                        val raw = codec.getOutputBuffer(oIdx)!!
                        if (info.size > 0 && info.presentationTimeUs >= inUs) {
                            raw.position(info.offset)
                            raw.limit(info.offset + info.size)
                            val ord = raw.order(ByteOrder.LITTLE_ENDIAN)
                            val ratio = sampleRate.toDouble() / TARGET_RATE.toDouble()
                            if (isFloat) {
                                val fb = ord.asFloatBuffer()
                                val frames = fb.remaining() / channels
                                while (fracPos < frames && outLen < maxSamples) {
                                    val f = fracPos.toInt()
                                    var m = 0f
                                    for (c in 0 until channels) m += fb.get(f * channels + c)
                                    out[outLen++] = (m / channels).coerceIn(-1f, 1f)
                                    fracPos += ratio
                                }
                                fracPos -= frames
                            } else {
                                val sb = ord.asShortBuffer()
                                val frames = sb.remaining() / channels
                                while (fracPos < frames && outLen < maxSamples) {
                                    val f = fracPos.toInt()
                                    var m = 0f
                                    for (c in 0 until channels) m += sb.get(f * channels + c) / 32768f
                                    out[outLen++] = (m / channels).coerceIn(-1f, 1f)
                                    fracPos += ratio
                                }
                                fracPos -= frames
                            }
                        }
                        codec.releaseOutputBuffer(oIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true
                    }
                }
                stalls = if (progressed) 0 else stalls + 1
            }
            return out.copyOf(outLen)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }
}
