package org.librecut.ai

object WhisperNative {
    val isLoaded: Boolean by lazy {
        try {
            System.loadLibrary("librecut_whisper")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    external fun transcribePcm16k(modelPath: String, pcm16kMono: FloatArray, language: String): String
}
