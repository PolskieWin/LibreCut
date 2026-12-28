package org.librecut.media

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Local 48 kHz mono 16-bit WAV voiceover recorder attaching recordings straight to the Audio track.
 */
class VoiceoverRecorder(private val context: Context) {
    private var recorder: AudioRecord? = null
    private var worker: Thread? = null
    @Volatile
    private var isRecording = false
    private var outputFile: File? = null
    private var startMs = 0L

    @SuppressLint("MissingPermission")
    fun start(): File {
        val sampleRate = 48_000
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            .coerceAtLeast(4096)
        val file = File(SafMediaStore.cacheDir(context), "vo_${UUID.randomUUID().toString().take(8)}.wav")
        val rec = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2,
        )
        check(rec.state == AudioRecord.STATE_INITIALIZED) { "Microphone failed to initialize" }
        outputFile = file
        recorder = rec
        isRecording = true
        startMs = System.currentTimeMillis()
        rec.startRecording()

        worker = Thread({
            val raf = RandomAccessFile(file, "rw")
            var dataBytes = 0L
            try {
                // Reserve 44-byte WAV header
                raf.write(ByteArray(44))
                val buf = ByteArray(minBuf)
                while (isRecording) {
                    val read = rec.read(buf, 0, buf.size)
                    if (read > 0) {
                        raf.write(buf, 0, read)
                        dataBytes += read
                    }
                }
                writeWavHeader(raf, dataBytes, sampleRate, 1, 16)
            } finally {
                runCatching { raf.close() }
            }
        }, "LibreCut-Voiceover").apply { start() }
        return file
    }

    /** Stops recording and returns `(wavFile, durationUs)`. */
    fun stop(): Pair<File, Long>? {
        if (!isRecording) return null
        isRecording = false
        val rec = recorder
        recorder = null
        runCatching { rec?.stop() }
        runCatching { rec?.release() }
        runCatching { worker?.join(1500) }
        worker = null
        val file = outputFile ?: return null
        outputFile = null
        val durUs = ((System.currentTimeMillis() - startMs) * 1000L).coerceAtLeast(250_000L)
        return if (file.exists() && file.length() > 44L) file to durUs else null
    }

    private fun writeWavHeader(raf: RandomAccessFile, dataLen: Long, sampleRate: Int, channels: Int, bits: Int) {
        val byteRate = sampleRate * channels * bits / 8
        val blockAlign = (channels * bits / 8).toShort()
        val hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt((36 + dataLen).toInt())
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1.toShort()) // PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign)
            putShort(bits.toShort())
            put("data".toByteArray())
            putInt(dataLen.toInt())
        }.array()
        raf.seek(0)
        raf.write(hdr)
    }
}
