package org.librecut.nativecore

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Panic-safe JNI gateway to `liblibrecut_core.so`.
 * Every `external fun` name is camelCase with zero underscores to match `jni_bridge.rs`.
 */
object NativeCore {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    val isLoaded: Boolean by lazy {
        try {
            System.loadLibrary("librecut_core")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    external fun coreVersion(): String
    external fun probeGpu(): String
    external fun listBuiltinLuts(): String
    external fun inspectMedia(path: String): String
    external fun losslessCut(srcPath: String, dstPath: String, rangesJson: String, snapToKeyframe: Boolean): String
    external fun losslessConcat(srcPathsJson: String, dstPath: String): String
    external fun planSmartCut(projectJson: String): String
    external fun analyzeLossless(projectJson: String): String
    external fun evaluateScene(projectJson: String, timestampUs: Long): String
    external fun saveProject(dirPath: String, projectJson: String): Boolean
    external fun loadProject(dirPath: String, projectId: String): String
    external fun listProjects(dirPath: String): String
    external fun deleteProject(dirPath: String, projectId: String): Boolean
    external fun parseSrt(srtText: String): String
    external fun exportSrt(entriesJson: String): String
    external fun extractWaveform(pcmSamples: FloatArray, channels: Int, buckets: Int): String
    external fun detectBeats(pcmSamples: FloatArray, channels: Int, sampleRate: Int): String
    external fun processAudioDsp(
        pcmSamples: FloatArray,
        channels: Int,
        sampleRate: Int,
        lowDb: Float,
        midDb: Float,
        highDb: Float,
        voiceFxName: String,
    ): Boolean

    external fun cleanAndNormalizeAudio(
        pcmSamples: FloatArray,
        channels: Int,
        noiseReduce: Float,
        normalizeLufs: Boolean,
    ): Boolean

    fun safeCoreVersion(): String = if (isLoaded) coreVersion() else "jvm-fallback"

    fun safeProbeGpu(): GpuProbeReport {
        if (!isLoaded) return GpuProbeReport(reason = "Native library not loaded; JVM mode")
        return runCatching { json.decodeFromString<GpuProbeReport>(probeGpu()) }
            .getOrDefault(GpuProbeReport(reason = "GPU probe unavailable"))
    }

    fun safeListLuts(): List<LutMeta> {
        if (!isLoaded) return listOf(LutMeta("none", "Original"))
        return runCatching { json.decodeFromString<List<LutMeta>>(listBuiltinLuts()) }
            .getOrDefault(listOf(LutMeta("none", "Original")))
    }

    fun safeAnalyzeLossless(project: Project): LosslessReport {
        if (!isLoaded) return LosslessReport(summary = "GPU render", reasons = listOf("Native core unavailable"))
        return runCatching {
            val payload = json.encodeToString(project)
            val raw = analyzeLossless(payload)
            if (raw.contains("\"error\"")) {
                return LosslessReport(summary = "GPU render", reasons = listOf("Analysis unavailable"))
            }
            json.decodeFromString<LosslessReport>(raw)
        }.getOrDefault(LosslessReport(summary = "GPU render"))
    }

    fun safePlanSmartCut(project: Project): CutPlan {
        if (!isLoaded) return CutPlan(reencodeReasons = listOf("Native core unavailable"))
        return runCatching {
            val payload = json.encodeToString(project)
            val raw = planSmartCut(payload)
            if (raw.contains("\"error\"")) {
                return CutPlan(reencodeReasons = listOf("Smart Cut analysis returned error"))
            }
            json.decodeFromString<CutPlan>(raw)
        }.getOrDefault(CutPlan(reencodeReasons = listOf("Smart Cut analysis failed")))
    }

    fun safeLosslessCut(
        srcPath: String,
        dstPath: String,
        ranges: List<TimeRangeUs>,
        snapToKeyframe: Boolean,
    ): LosslessOutputStats {
        if (!isLoaded) return LosslessOutputStats(error = "Native core unavailable")
        return runCatching {
            val rJson = json.encodeToString(ranges)
            json.decodeFromString<LosslessOutputStats>(losslessCut(srcPath, dstPath, rJson, snapToKeyframe))
        }.getOrElse { LosslessOutputStats(error = it.message ?: "Lossless cut failed") }
    }

    fun safeLosslessConcat(srcPaths: List<String>, dstPath: String): LosslessOutputStats {
        if (!isLoaded) return LosslessOutputStats(error = "Native core unavailable")
        return runCatching {
            val pJson = json.encodeToString(srcPaths)
            json.decodeFromString<LosslessOutputStats>(losslessConcat(pJson, dstPath))
        }.getOrElse { LosslessOutputStats(error = it.message ?: "Lossless concat failed") }
    }

    fun safeParseSrt(text: String): List<SrtEntry> {
        if (!isLoaded) return emptyList()
        return runCatching { json.decodeFromString<List<SrtEntry>>(parseSrt(text)) }.getOrDefault(emptyList())
    }
}
