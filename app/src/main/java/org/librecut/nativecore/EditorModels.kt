package org.librecut.nativecore

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class AspectRatio(val label: String) {
    @SerialName("9:16") PORTRAIT_9_16("9:16"),
    @SerialName("16:9") LANDSCAPE_16_9("16:9"),
    @SerialName("1:1") SQUARE_1_1("1:1"),
    @SerialName("4:5") PORTRAIT_4_5("4:5"),
    @SerialName("4:3") CLASSIC_4_3("4:3"),
    @SerialName("21:9") CINEMA_21_9("21:9"),
}

@Serializable
data class CanvasBackground(
    val mode: String = "fit",
    val radius: Float = 24f,
    val argb: Long = 0xFF0D0D0FL,
)

@Serializable
enum class TrackKind {
    @SerialName("main_video") MAIN_VIDEO,
    @SerialName("overlay") OVERLAY,
    @SerialName("text") TEXT,
    @SerialName("sticker") STICKER,
    @SerialName("audio") AUDIO,
}

@Serializable
enum class BlendMode(val label: String) {
    @SerialName("normal") NORMAL("Normal"),
    @SerialName("screen") SCREEN("Screen"),
    @SerialName("multiply") MULTIPLY("Multiply"),
    @SerialName("overlay") OVERLAY("Overlay"),
    @SerialName("darken") DARKEN("Darken"),
    @SerialName("lighten") LIGHTEN("Lighten"),
    @SerialName("add") ADD("Add"),
}

@Serializable
data class Transform(
    val x: Float = 0f,
    val y: Float = 0f,
    val scale: Float = 1f,
    @SerialName("rotation_deg") val rotationDeg: Float = 0f,
    val opacity: Float = 1f,
    @SerialName("flip_h") val flipH: Boolean = false,
    @SerialName("flip_v") val flipV: Boolean = false,
    @SerialName("blend_mode") val blendMode: BlendMode = BlendMode.NORMAL,
)

@Serializable
data class ColorGrading(
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val exposure: Float = 0f,
    val sharpen: Float = 0f,
    val highlights: Float = 0f,
    val shadows: Float = 0f,
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val vignette: Float = 0f,
    val grain: Float = 0f,
    val fade: Float = 0f,
    @SerialName("lut_id") val lutId: String? = null,
    @SerialName("lut_intensity") val lutIntensity: Float = 0f,
) {
    val isNeutral: Boolean
        get() = listOf(brightness, contrast, saturation, exposure, sharpen, highlights, shadows, temperature, tint, vignette, grain, fade)
            .all { kotlin.math.abs(it) < 0.001f } && (lutId == null || lutId == "none" || lutIntensity < 0.001f)
}

@Serializable
enum class EffectType(val label: String, val index: Int) {
    @SerialName("none") NONE("None", 0),
    @SerialName("glitch") GLITCH("Glitch", 1),
    @SerialName("rgb_split") RGB_SPLIT("RGB split", 2),
    @SerialName("blur") BLUR("Blur", 3),
    @SerialName("vhs_retro") VHS_RETRO("VHS", 4),
    @SerialName("shake") SHAKE("Shake", 5),
    @SerialName("zoom_pulse") ZOOM_PULSE("Zoom pulse", 6),
    @SerialName("black_white") BLACK_WHITE("B&W", 7),
    @SerialName("sepia") SEPIA("Sepia", 8),
    @SerialName("edge_glow") EDGE_GLOW("Edge", 9),
    @SerialName("halation") HALATION("Halation", 10),
}

@Serializable
data class VideoEffect(
    @SerialName("effect_type") val effectType: EffectType = EffectType.NONE,
    val intensity: Float = 0f,
)

@Serializable
enum class TransitionType(val label: String, val index: Int) {
    @SerialName("none") NONE("None", 0),
    @SerialName("dissolve") DISSOLVE("Dissolve", 1),
    @SerialName("fade_black") FADE_BLACK("Fade black", 2),
    @SerialName("fade_white") FADE_WHITE("Fade white", 3),
    @SerialName("slide_left") SLIDE_LEFT("Slide left", 4),
    @SerialName("slide_right") SLIDE_RIGHT("Slide right", 5),
    @SerialName("slide_up") SLIDE_UP("Slide up", 6),
    @SerialName("slide_down") SLIDE_DOWN("Slide down", 7),
    @SerialName("zoom_in") ZOOM_IN("Zoom in", 8),
    @SerialName("zoom_out") ZOOM_OUT("Zoom out", 9),
    @SerialName("wipe_left") WIPE_LEFT("Wipe left", 10),
    @SerialName("wipe_right") WIPE_RIGHT("Wipe right", 11),
    @SerialName("radial_blur") RADIAL_BLUR("Iris", 12),
    @SerialName("glitch_cut") GLITCH_CUT("Glitch cut", 13),
}

@Serializable
data class Transition(
    @SerialName("transition_type") val transitionType: TransitionType = TransitionType.NONE,
    @SerialName("duration_us") val durationUs: Long = 0L,
)

@Serializable
enum class MaskShape(val label: String, val index: Int) {
    @SerialName("none") NONE("None", 0),
    @SerialName("linear") LINEAR("Split", 1),
    @SerialName("circle") CIRCLE("Circle", 2),
    @SerialName("rectangle") RECTANGLE("Rectangle", 3),
    @SerialName("mirror") MIRROR("Mirror", 4),
}

@Serializable
data class MaskConfig(
    val shape: MaskShape = MaskShape.NONE,
    @SerialName("center_x") val centerX: Float = 0.5f,
    @SerialName("center_y") val centerY: Float = 0.5f,
    @SerialName("size_x") val sizeX: Float = 0.5f,
    @SerialName("size_y") val sizeY: Float = 0.5f,
    @SerialName("rotation_deg") val rotationDeg: Float = 0f,
    val feather: Float = 0.05f,
    val invert: Boolean = false,
)

@Serializable
data class ChromaKeyConfig(
    val enabled: Boolean = false,
    val r: Float = 0f,
    val g: Float = 1f,
    val b: Float = 0f,
    val similarity: Float = 0.3f,
    val smoothness: Float = 0.1f,
    val spill: Float = 0.5f,
)

@Serializable
data class SpeedPoint(val t: Float, val speed: Float)

@Serializable
data class SpeedConfig(
    @SerialName("constant_rate") val constantRate: Float = 1f,
    @SerialName("preserve_pitch") val preservePitch: Boolean = true,
    @SerialName("curve_preset") val curvePreset: String = "normal",
    @SerialName("curve_points") val curvePoints: List<SpeedPoint> = emptyList(),
)

@Serializable
enum class VoiceFx(val label: String, val id: String) {
    @SerialName("none") NONE("None", "none"),
    @SerialName("deep") DEEP("Deep", "deep"),
    @SerialName("chipmunk") CHIPMUNK("High", "chipmunk"),
    @SerialName("robot") ROBOT("Robot", "robot"),
    @SerialName("echo") ECHO("Echo", "echo"),
    @SerialName("phone") PHONE("Phone", "phone"),
    @SerialName("megaphone") MEGAPHONE("Megaphone", "megaphone"),
}

@Serializable
data class AudioConfig(
    val volume: Float = 1f,
    val muted: Boolean = false,
    @SerialName("fade_in_us") val fadeInUs: Long = 0L,
    @SerialName("fade_out_us") val fadeOutUs: Long = 0L,
    @SerialName("eq_low_db") val eqLowDb: Float = 0f,
    @SerialName("eq_mid_db") val eqMidDb: Float = 0f,
    @SerialName("eq_high_db") val eqHighDb: Float = 0f,
    @SerialName("voice_fx") val voiceFx: VoiceFx = VoiceFx.NONE,
    @SerialName("beat_markers_us") val beatMarkersUs: List<Long> = emptyList(),
    @SerialName("noise_reduce") val noiseReduce: Float = 0f,
    @SerialName("normalize_lufs") val normalizeLufs: Boolean = false,
)

@Serializable
data class ClipAnimation(
    @SerialName("in_type") val inType: String = "none",
    @SerialName("in_duration_us") val inDurationUs: Long = 450_000L,
    @SerialName("out_type") val outType: String = "none",
    @SerialName("out_duration_us") val outDurationUs: Long = 450_000L,
    @SerialName("combo_type") val comboType: String = "none",
) {
    val isActive: Boolean get() = inType != "none" || outType != "none" || comboType != "none"
}

@Serializable
data class TextConfig(
    val text: String = "Caption",
    @SerialName("font_family") val fontFamily: String = "sans-serif",
    @SerialName("size_sp") val sizeSp: Float = 28f,
    @SerialName("color_argb") val colorArgb: Long = 0xFFFFFFFFL,
    @SerialName("stroke_color_argb") val strokeColorArgb: Long = 0xFF000000L,
    @SerialName("stroke_width") val strokeWidth: Float = 0f,
    @SerialName("background_argb") val backgroundArgb: Long = 0x00000000L,
    val alignment: String = "center",
    val animation: String = "none",
)

@Serializable
data class StickerConfig(
    @SerialName("sticker_id") val stickerId: String,
    val label: String,
)

@Serializable
enum class KeyframeProperty {
    @SerialName("x") X,
    @SerialName("y") Y,
    @SerialName("scale") SCALE,
    @SerialName("rotation") ROTATION,
    @SerialName("opacity") OPACITY,
    @SerialName("volume") VOLUME,
    @SerialName("brightness") BRIGHTNESS,
    @SerialName("contrast") CONTRAST,
    @SerialName("saturation") SATURATION,
}

@Serializable
data class EasingCurve(
    val kind: String = "linear",
    val x1: Float = 0.25f,
    val y1: Float = 0.1f,
    val x2: Float = 0.25f,
    val y2: Float = 1.0f,
)

@Serializable
data class Keyframe(
    val id: String,
    val property: KeyframeProperty,
    @SerialName("time_us") val timeUs: Long,
    val value: Float,
    val easing: EasingCurve = EasingCurve(),
)

@Serializable
data class Clip(
    val id: String,
    @SerialName("source_uri") val sourceUri: String = "",
    @SerialName("source_path") val sourcePath: String = "",
    @SerialName("source_name") val sourceName: String = "",
    @SerialName("timeline_start_us") val timelineStartUs: Long = 0L,
    @SerialName("source_in_us") val sourceInUs: Long = 0L,
    @SerialName("source_out_us") val sourceOutUs: Long = 0L,
    @SerialName("source_duration_us") val sourceDurationUs: Long = 0L,
    @SerialName("source_width") val sourceWidth: Int = 1080,
    @SerialName("source_height") val sourceHeight: Int = 1920,
    @SerialName("rotation_deg") val rotationDeg: Int = 0,
    val reversed: Boolean = false,
    @SerialName("is_freeze_frame") val isFreezeFrame: Boolean = false,
    @SerialName("ai_cutout_enabled") val aiCutoutEnabled: Boolean = false,
    val animation: ClipAnimation = ClipAnimation(),
    val transform: Transform = Transform(),
    @SerialName("color_grading") val colorGrading: ColorGrading = ColorGrading(),
    val effect: VideoEffect = VideoEffect(),
    @SerialName("transition_in") val transitionIn: Transition = Transition(),
    val mask: MaskConfig = MaskConfig(),
    @SerialName("chroma_key") val chromaKey: ChromaKeyConfig = ChromaKeyConfig(),
    val speed: SpeedConfig = SpeedConfig(),
    val audio: AudioConfig = AudioConfig(),
    val text: TextConfig? = null,
    val sticker: StickerConfig? = null,
    val keyframes: List<Keyframe> = emptyList(),
) {
    val rawSpanUs: Long get() = (sourceOutUs - sourceInUs).coerceAtLeast(0L)
    val durationUs: Long
        get() = (rawSpanUs.toDouble() / speed.constantRate.coerceIn(0.1f, 100f)).toLong().coerceAtLeast(1L)
    val timelineEndUs: Long get() = timelineStartUs + durationUs
}

@Serializable
data class Track(
    val id: String,
    val name: String,
    val kind: TrackKind,
    val muted: Boolean = false,
    val locked: Boolean = false,
    val clips: List<Clip> = emptyList(),
)

@Serializable
data class Project(
    val id: String,
    val name: String,
    @SerialName("created_at_ms") val createdAtMs: Long,
    @SerialName("updated_at_ms") val updatedAtMs: Long,
    @SerialName("aspect_ratio") val aspectRatio: AspectRatio = AspectRatio.PORTRAIT_9_16,
    val fps: Int = 30,
    val background: CanvasBackground = CanvasBackground(),
    val tracks: List<Track> = defaultTracks(),
) {
    val totalDurationUs: Long
        get() = tracks.flatMap { it.clips }.maxOfOrNull { it.timelineEndUs } ?: 0L

    companion object {
        fun defaultTracks(): List<Track> = listOf(
            Track("track_main", "Video", TrackKind.MAIN_VIDEO),
            Track("track_overlay", "Overlay", TrackKind.OVERLAY),
            Track("track_text", "Text", TrackKind.TEXT),
            Track("track_sticker", "Stickers", TrackKind.STICKER),
            Track("track_audio", "Audio", TrackKind.AUDIO),
        )
    }
}

@Serializable
data class ProjectSummary(
    val id: String,
    val name: String,
    @SerialName("updated_at_ms") val updatedAtMs: Long,
    @SerialName("duration_us") val durationUs: Long,
    @SerialName("clip_count") val clipCount: Int,
    @SerialName("aspect_ratio") val aspectRatio: String,
)

@Serializable
enum class ExportStrategy {
    @SerialName("pure_lossless") PURE_LOSSLESS,
    @SerialName("smart_cut") SMART_CUT,
    @SerialName("full_gpu_render") FULL_GPU_RENDER,
}

@Serializable
data class SmartCutSegment(
    val kind: String,
    @SerialName("source_path") val sourcePath: String,
    @SerialName("in_us") val inUs: Long = 0L,
    @SerialName("out_us") val outUs: Long = 0L,
    @SerialName("sample_start") val sampleStart: Int = 0,
    @SerialName("sample_end") val sampleEnd: Int = 0,
    @SerialName("keyframe_us") val keyframeUs: Long = 0L,
    @SerialName("trim_in_us") val trimInUs: Long = 0L,
    @SerialName("trim_out_us") val trimOutUs: Long = 0L,
)

@Serializable
data class CutPlan(
    val strategy: ExportStrategy = ExportStrategy.FULL_GPU_RENDER,
    val segments: List<SmartCutSegment> = emptyList(),
    @SerialName("lossless_copy_ratio") val losslessCopyRatio: Float = 0f,
    @SerialName("total_duration_us") val totalDurationUs: Long = 0L,
    @SerialName("reencode_reasons") val reencodeReasons: List<String> = emptyList(),
)

@Serializable
data class LosslessReport(
    val strategy: ExportStrategy = ExportStrategy.FULL_GPU_RENDER,
    @SerialName("lossless_copy_ratio") val losslessCopyRatio: Float = 0f,
    @SerialName("eligible_clip_ids") val eligibleClipIds: List<String> = emptyList(),
    val summary: String = "GPU render",
    val reasons: List<String> = emptyList(),
)

@Serializable
data class TimeRangeUs(
    @SerialName("start_us") val startUs: Long,
    @SerialName("end_us") val endUs: Long,
)

@Serializable
data class LosslessOutputStats(
    @SerialName("output_path") val outputPath: String = "",
    @SerialName("output_bytes") val outputBytes: Long = 0L,
    @SerialName("video_samples_copied") val videoSamplesCopied: Int = 0,
    @SerialName("audio_samples_copied") val audioSamplesCopied: Int = 0,
    @SerialName("duration_us") val durationUs: Long = 0L,
    @SerialName("zero_reencode") val zeroReencode: Boolean = false,
    val error: String? = null,
)

@Serializable
data class GpuProbeReport(
    @SerialName("selected_backend") val selectedBackend: String = "gles30",
    @SerialName("vulkan_available") val vulkanAvailable: Boolean = false,
    @SerialName("vulkan_device_name") val vulkanDeviceName: String = "Unavailable",
    @SerialName("vulkan_api_version") val vulkanApiVersion: String = "0.0.0",
    @SerialName("has_compute_queue") val hasComputeQueue: Boolean = false,
    @SerialName("max_image_dim") val maxImageDim: Int = 0,
    @SerialName("is_software_adapter") val isSoftwareAdapter: Boolean = false,
    val score: Int = 0,
    val reason: String = "Running in OpenGL ES 3.0 mode",
)

@Serializable
data class LutMeta(val id: String, val name: String)

@Serializable
data class SrtEntry(
    val index: Int = 1,
    @SerialName("start_us") val startUs: Long = 0L,
    @SerialName("end_us") val endUs: Long = 2_000_000L,
    val text: String = "",
)

@Serializable
data class ExportOptions(
    val resolutionShortEdge: Int = 1080,
    val fps: Int = 30,
    val bitrateMbps: Int = 12,
    val useHevc: Boolean = false,
    val preferLossless: Boolean = true,
)

@Serializable
data class ThemePrefs(
    val darkTheme: Boolean = true,
    val dynamicColor: Boolean = false,
    val amoledBlack: Boolean = false,
)

object TimecodeFormatter {
    fun formatTabular(us: Long): String {
        val clamped = us.coerceAtLeast(0L)
        val totalCs = clamped / 10_000L
        val cs = totalCs % 100L
        val totalSec = totalCs / 100L
        val sec = totalSec % 60L
        val min = totalSec / 60L
        return if (min >= 60) {
            val hr = min / 60L
            val m = min % 60L
            "%d:%02d:%02d.%02d".format(hr, m, sec, cs)
        } else {
            "%02d:%02d.%02d".format(min, sec, cs)
        }
    }

    fun formatDurationShort(us: Long): String {
        val sec = (us.coerceAtLeast(0L) / 1_000_000L)
        val m = sec / 60L
        val s = sec % 60L
        return "%d:%02d".format(m, s)
    }

    fun formatStrategyBadge(report: LosslessReport): String = when (report.strategy) {
        ExportStrategy.PURE_LOSSLESS -> "Lossless"
        ExportStrategy.SMART_CUT -> "Smart ${(report.losslessCopyRatio * 100).toInt()}%"
        ExportStrategy.FULL_GPU_RENDER -> "GPU"
    }
}
