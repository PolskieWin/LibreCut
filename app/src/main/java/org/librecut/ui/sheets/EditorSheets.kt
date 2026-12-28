package org.librecut.ui.sheets

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import org.librecut.nativecore.AspectRatio
import org.librecut.nativecore.AudioConfig
import org.librecut.nativecore.CanvasBackground
import org.librecut.nativecore.ChromaKeyConfig
import org.librecut.nativecore.Clip
import org.librecut.nativecore.ColorGrading
import org.librecut.nativecore.EffectType
import org.librecut.nativecore.ExportOptions
import org.librecut.nativecore.ExportStrategy
import org.librecut.nativecore.GpuProbeReport
import org.librecut.nativecore.LosslessReport
import org.librecut.nativecore.LutMeta
import org.librecut.nativecore.MaskConfig
import org.librecut.nativecore.MaskShape
import org.librecut.nativecore.SpeedConfig
import org.librecut.nativecore.TextConfig
import org.librecut.nativecore.Transition
import org.librecut.nativecore.TransitionType
import org.librecut.nativecore.VideoEffect
import org.librecut.nativecore.VoiceFx
import org.librecut.ui.ActiveSheet
import org.librecut.ui.EditorUiState
import org.librecut.ui.theme.LocalStudioColors
import org.librecut.ui.theme.TabularMonoStyle

@Composable
fun StudioSheetHost(
    ui: EditorUiState,
    onDismiss: () -> Unit,
    onUpdateSpeed: (SpeedConfig) -> Unit,
    onUpdateGrading: (ColorGrading) -> Unit,
    onUpdateEffect: (VideoEffect) -> Unit,
    onUpdateTransition: (Transition) -> Unit,
    onUpdateMask: (MaskConfig) -> Unit,
    onUpdateChroma: (ChromaKeyConfig) -> Unit,
    onAddText: (TextConfig) -> Unit,
    onImportSrt: (String) -> Unit,
    onAddSticker: (String, String) -> Unit,
    onUpdateAudio: (AudioConfig) -> Unit,
    onImportAudio: () -> Unit,
    onUpdateAspect: (AspectRatio) -> Unit,
    onUpdateBackground: (CanvasBackground) -> Unit,
    onUpdateFps: (Int) -> Unit,
    onStartExport: (ExportOptions) -> Unit,
    onClearExport: () -> Unit,
) {
    val sheet = ui.activeSheet
    if (sheet == ActiveSheet.None) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val clip = ui.selectedClip
            when (sheet) {
                ActiveSheet.Speed -> if (clip != null) SpeedSheetBody(clip, onUpdateSpeed)
                ActiveSheet.Adjust -> if (clip != null) AdjustSheetBody(clip, onUpdateGrading)
                ActiveSheet.Filters -> if (clip != null) FiltersSheetBody(clip, ui.builtinLuts, onUpdateGrading)
                ActiveSheet.Effects -> if (clip != null) EffectsSheetBody(clip, onUpdateEffect)
                ActiveSheet.Transition -> if (clip != null) TransitionSheetBody(clip, onUpdateTransition)
                ActiveSheet.Mask -> if (clip != null) MaskSheetBody(clip, onUpdateMask)
                ActiveSheet.Chroma -> if (clip != null) ChromaSheetBody(clip, onUpdateChroma)
                ActiveSheet.Text -> TextAndSrtSheetBody(onAddText, onImportSrt, onDismiss)
                ActiveSheet.Sticker -> StickerSheetBody(onAddSticker, onDismiss)
                ActiveSheet.Audio -> AudioSheetBody(clip, onUpdateAudio, onImportAudio)
                ActiveSheet.Canvas -> ui.activeProject?.let {
                    CanvasSheetBody(it.aspectRatio, it.background, it.fps, onUpdateAspect, onUpdateBackground, onUpdateFps)
                }
                ActiveSheet.Export -> ExportSheetBody(ui.losslessReport, ui.exportState.running, ui.exportState.progress, ui.exportState.status, ui.exportState.result?.displayName, ui.exportState.error, onStartExport, onClearExport)
                ActiveSheet.Settings -> SettingsSheetBody(ui.gpuReport)
                ActiveSheet.None -> Unit
            }
        }
    }
}

@Composable
private fun SheetHeader(title: String, trailing: String? = null) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (trailing != null) {
            Text(trailing, style = TabularMonoStyle.copy(color = MaterialTheme.colorScheme.onSurfaceVariant))
        }
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    formatted: String,
    onChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(formatted, style = TabularMonoStyle.copy(color = MaterialTheme.colorScheme.onSurface))
        }
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun SpeedSheetBody(clip: Clip, onUpdate: (SpeedConfig) -> Unit) {
    val sp = clip.speed
    SheetHeader("Speed", "%.2fx".format(sp.constantRate))
    LabeledSlider(
        label = "Rate",
        value = sp.constantRate,
        range = 0.25f..8.0f,
        formatted = "%.2fx".format(sp.constantRate),
        onChange = { onUpdate(sp.copy(constantRate = it)) },
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        listOf("normal" to "Normal", "montage" to "Montage", "hero" to "Hero", "bullet" to "Bullet", "jump_cut" to "Jump cut", "flash_in" to "Flash in", "flash_out" to "Flash out").forEach { (id, label) ->
            FilterChip(
                selected = sp.curvePreset == id,
                onClick = { onUpdate(sp.copy(curvePreset = id)) },
                label = { Text(label) },
            )
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Keep audio pitch", style = MaterialTheme.typography.bodyMedium)
        Switch(checked = sp.preservePitch, onCheckedChange = { onUpdate(sp.copy(preservePitch = it)) })
    }
}

@Composable
private fun AdjustSheetBody(clip: Clip, onUpdate: (ColorGrading) -> Unit) {
    val g = clip.colorGrading
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text("Color grading", style = MaterialTheme.typography.titleMedium)
        TextButton(onClick = { onUpdate(ColorGrading(lutId = g.lutId, lutIntensity = g.lutIntensity)) }) {
            Text("Reset")
        }
    }
    LabeledSlider("Brightness", g.brightness, -1f..1f, "%+.2f".format(g.brightness)) { onUpdate(g.copy(brightness = it)) }
    LabeledSlider("Contrast", g.contrast, -1f..1f, "%+.2f".format(g.contrast)) { onUpdate(g.copy(contrast = it)) }
    LabeledSlider("Saturation", g.saturation, -1f..1f, "%+.2f".format(g.saturation)) { onUpdate(g.copy(saturation = it)) }
    LabeledSlider("Exposure", g.exposure, -1f..1f, "%+.2f".format(g.exposure)) { onUpdate(g.copy(exposure = it)) }
    LabeledSlider("Highlights", g.highlights, -1f..1f, "%+.2f".format(g.highlights)) { onUpdate(g.copy(highlights = it)) }
    LabeledSlider("Shadows", g.shadows, -1f..1f, "%+.2f".format(g.shadows)) { onUpdate(g.copy(shadows = it)) }
    LabeledSlider("Temperature", g.temperature, -1f..1f, "%+.2f".format(g.temperature)) { onUpdate(g.copy(temperature = it)) }
    LabeledSlider("Tint", g.tint, -1f..1f, "%+.2f".format(g.tint)) { onUpdate(g.copy(tint = it)) }
    LabeledSlider("Vignette", g.vignette, 0f..1f, "%.2f".format(g.vignette)) { onUpdate(g.copy(vignette = it)) }
    LabeledSlider("Grain", g.grain, 0f..1f, "%.2f".format(g.grain)) { onUpdate(g.copy(grain = it)) }
    LabeledSlider("Fade", g.fade, 0f..1f, "%.2f".format(g.fade)) { onUpdate(g.copy(fade = it)) }
}

@Composable
private fun FiltersSheetBody(clip: Clip, luts: List<LutMeta>, onUpdate: (ColorGrading) -> Unit) {
    val g = clip.colorGrading
    SheetHeader("3D LUT filters", "${(g.lutIntensity * 100).toInt()}%")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        luts.forEach { lut ->
            FilterChip(
                selected = (g.lutId ?: "none") == lut.id,
                onClick = { onUpdate(g.copy(lutId = lut.id, lutIntensity = if (lut.id == "none") 0f else if (g.lutIntensity < 0.05f) 0.8f else g.lutIntensity)) },
                label = { Text(lut.name) },
            )
        }
    }
    LabeledSlider("Intensity", g.lutIntensity, 0f..1f, "${(g.lutIntensity * 100).toInt()}%") {
        onUpdate(g.copy(lutIntensity = it))
    }
}

@Composable
private fun EffectsSheetBody(clip: Clip, onUpdate: (VideoEffect) -> Unit) {
    val e = clip.effect
    SheetHeader("Video effects", "${(e.intensity * 100).toInt()}%")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        EffectType.entries.forEach { type ->
            FilterChip(
                selected = e.effectType == type,
                onClick = { onUpdate(e.copy(effectType = type, intensity = if (type == EffectType.NONE) 0f else if (e.intensity < 0.05f) 0.6f else e.intensity)) },
                label = { Text(type.label) },
            )
        }
    }
    LabeledSlider("Strength", e.intensity, 0f..1f, "${(e.intensity * 100).toInt()}%") {
        onUpdate(e.copy(intensity = it))
    }
}

@Composable
private fun TransitionSheetBody(clip: Clip, onUpdate: (Transition) -> Unit) {
    val tr = clip.transitionIn
    SheetHeader("Clip transition", "%.2fs".format(tr.durationUs / 1_000_000f))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        TransitionType.entries.forEach { type ->
            FilterChip(
                selected = tr.transitionType == type,
                onClick = { onUpdate(tr.copy(transitionType = type, durationUs = if (type == TransitionType.NONE) 0L else if (tr.durationUs == 0L) 500_000L else tr.durationUs)) },
                label = { Text(type.label) },
            )
        }
    }
    val durSec = (tr.durationUs / 1_000_000f).coerceIn(0.1f, 2.0f)
    LabeledSlider("Duration", durSec, 0.1f..2.0f, "%.2fs".format(durSec)) {
        onUpdate(tr.copy(durationUs = (it * 1_000_000f).toLong()))
    }
}

@Composable
private fun MaskSheetBody(clip: Clip, onUpdate: (MaskConfig) -> Unit) {
    val m = clip.mask
    SheetHeader("Mask")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        MaskShape.entries.forEach { shape ->
            FilterChip(
                selected = m.shape == shape,
                onClick = { onUpdate(m.copy(shape = shape)) },
                label = { Text(shape.label) },
            )
        }
    }
    LabeledSlider("Feather", m.feather, 0f..0.4f, "%.2f".format(m.feather)) { onUpdate(m.copy(feather = it)) }
    LabeledSlider("Scale X", m.sizeX, 0.1f..1.0f, "%.2f".format(m.sizeX)) { onUpdate(m.copy(sizeX = it)) }
    LabeledSlider("Scale Y", m.sizeY, 0.1f..1.0f, "%.2f".format(m.sizeY)) { onUpdate(m.copy(sizeY = it)) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text("Invert mask", style = MaterialTheme.typography.bodyMedium)
        Switch(checked = m.invert, onCheckedChange = { onUpdate(m.copy(invert = it)) })
    }
}

@Composable
private fun ChromaSheetBody(clip: Clip, onUpdate: (ChromaKeyConfig) -> Unit) {
    val ck = clip.chromaKey
    SheetHeader("Chroma key")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text("Enable key", style = MaterialTheme.typography.bodyMedium)
        Switch(checked = ck.enabled, onCheckedChange = { onUpdate(ck.copy(enabled = it)) })
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = ck.g > 0.7f, onClick = { onUpdate(ck.copy(r = 0f, g = 1f, b = 0f, enabled = true)) }, label = { Text("Green") })
        FilterChip(selected = ck.b > 0.7f, onClick = { onUpdate(ck.copy(r = 0f, g = 0f, b = 1f, enabled = true)) }, label = { Text("Blue") })
    }
    LabeledSlider("Similarity", ck.similarity, 0.05f..0.8f, "%.2f".format(ck.similarity)) { onUpdate(ck.copy(similarity = it)) }
    LabeledSlider("Smoothness", ck.smoothness, 0.01f..0.5f, "%.2f".format(ck.smoothness)) { onUpdate(ck.copy(smoothness = it)) }
    LabeledSlider("Spill suppress", ck.spill, 0f..1f, "%.2f".format(ck.spill)) { onUpdate(ck.copy(spill = it)) }
}

@Composable
private fun TextAndSrtSheetBody(onAddText: (TextConfig) -> Unit, onImportSrt: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var srtMode by remember { mutableStateOf(false) }
    var sizeSp by remember { mutableFloatStateOf(28f) }

    SheetHeader(if (srtMode) "Import SRT captions" else "Add text overlay")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = !srtMode, onClick = { srtMode = false }, label = { Text("Text") })
        FilterChip(selected = srtMode, onClick = { srtMode = true }, label = { Text("SRT import") })
    }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        label = { Text(if (srtMode) "Paste .srt content" else "Caption text") },
        minLines = if (srtMode) 5 else 2,
        modifier = Modifier.fillMaxWidth(),
    )
    if (!srtMode) {
        LabeledSlider("Size", sizeSp, 14f..56f, "${sizeSp.toInt()}sp") { sizeSp = it }
    }
    Button(
        onClick = {
            if (text.isNotBlank()) {
                if (srtMode) onImportSrt(text) else onAddText(TextConfig(text = text.trim(), sizeSp = sizeSp))
                onDismiss()
            }
        },
        modifier = Modifier.fillMaxWidth().height(48.dp),
    ) {
        Text(if (srtMode) "Import captions" else "Place at playhead")
    }
}

@Composable
private fun StickerSheetBody(onAddSticker: (String, String) -> Unit, onDismiss: () -> Unit) {
    SheetHeader("Vector badges")
    val items = listOf("rec" to "REC", "4k" to "4K", "hdr" to "HDR", "arrow" to "Arrow", "frame" to "Frame", "note" to "Note")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        items.forEach { (id, label) ->
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .border(1.dp, LocalStudioColors.current.hairline, RoundedCornerShape(10.dp))
                    .clickable {
                        onAddSticker(id, label)
                        onDismiss()
                    }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Text(label, style = TabularMonoStyle.copy(color = MaterialTheme.colorScheme.onSurface))
            }
        }
    }
}

@Composable
private fun AudioSheetBody(clip: Clip?, onUpdate: (AudioConfig) -> Unit, onImportAudio: () -> Unit) {
    SheetHeader("Audio mixer")
    OutlinedButton(onClick = onImportAudio, modifier = Modifier.fillMaxWidth().height(48.dp)) {
        Text("Import audio file")
    }
    if (clip != null) {
        val a = clip.audio
        LabeledSlider("Volume", a.volume, 0f..2f, "${(a.volume * 100).toInt()}%") { onUpdate(a.copy(volume = it)) }
        LabeledSlider("Low EQ", a.eqLowDb, -12f..12f, "%+.1f dB".format(a.eqLowDb)) { onUpdate(a.copy(eqLowDb = it)) }
        LabeledSlider("Mid EQ", a.eqMidDb, -12f..12f, "%+.1f dB".format(a.eqMidDb)) { onUpdate(a.copy(eqMidDb = it)) }
        LabeledSlider("High EQ", a.eqHighDb, -12f..12f, "%+.1f dB".format(a.eqHighDb)) { onUpdate(a.copy(eqHighDb = it)) }
        Text("Voice FX", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            VoiceFx.entries.forEach { fx ->
                FilterChip(
                    selected = a.voiceFx == fx,
                    onClick = { onUpdate(a.copy(voiceFx = fx)) },
                    label = { Text(fx.label) },
                )
            }
        }
    }
}

@Composable
private fun CanvasSheetBody(
    ratio: AspectRatio,
    bg: CanvasBackground,
    fps: Int,
    onUpdateAspect: (AspectRatio) -> Unit,
    onUpdateBackground: (CanvasBackground) -> Unit,
    onUpdateFps: (Int) -> Unit,
) {
    SheetHeader("Canvas & frame rate")
    Text("Aspect ratio", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        AspectRatio.entries.forEach { r ->
            FilterChip(selected = ratio == r, onClick = { onUpdateAspect(r) }, label = { Text(r.label) })
        }
    }
    Text("Framing", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("fit" to "Fit", "fill" to "Fill", "blur" to "Blur pad").forEach { (mode, label) ->
            FilterChip(selected = bg.mode == mode, onClick = { onUpdateBackground(bg.copy(mode = mode)) }, label = { Text(label) })
        }
    }
    Text("Frame rate", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(24, 30, 60).forEach { f ->
            FilterChip(selected = fps == f, onClick = { onUpdateFps(f) }, label = { Text("$f fps") })
        }
    }
}

@Composable
private fun ExportSheetBody(
    report: LosslessReport,
    running: Boolean,
    progress: Float,
    status: String,
    resultName: String?,
    error: String?,
    onStart: (ExportOptions) -> Unit,
    onClear: () -> Unit,
) {
    val studio = LocalStudioColors.current
    var resolution by remember { mutableIntStateOf(1080) }
    var fps by remember { mutableIntStateOf(30) }
    var preferLossless by remember { mutableStateOf(true) }

    SheetHeader("Export video")
    val badgeColor = when (report.strategy) {
        ExportStrategy.PURE_LOSSLESS -> studio.lossless
        ExportStrategy.SMART_CUT -> studio.playhead
        ExportStrategy.FULL_GPU_RENDER -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(report.summary, style = MaterialTheme.typography.titleSmall, color = badgeColor)
            val detail = report.reasons.firstOrNull() ?: if (report.strategy == ExportStrategy.PURE_LOSSLESS) {
                "Zero re-encoding. Preserves original quality bit-for-bit."
            } else {
                "Only partial edge GOPs are re-encoded. Middle segments stream-copy."
            }
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text("Prefer lossless / Smart Cut", style = MaterialTheme.typography.bodyMedium)
        Switch(checked = preferLossless, onCheckedChange = { preferLossless = it })
    }

    if (!preferLossless || report.strategy == ExportStrategy.FULL_GPU_RENDER) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(720, 1080, 2160).forEach { r ->
                FilterChip(selected = resolution == r, onClick = { resolution = r }, label = { Text("${r}p") })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(24, 30, 60).forEach { f ->
                FilterChip(selected = fps == f, onClick = { fps = f }, label = { Text("${f}fps") })
            }
        }
    }

    if (running) {
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        Text(status, style = TabularMonoStyle.copy(color = MaterialTheme.colorScheme.onSurfaceVariant))
    } else if (resultName != null) {
        Text("Saved to Movies/LibreCut/$resultName", style = MaterialTheme.typography.bodySmall, color = studio.lossless)
        OutlinedButton(onClick = onClear, modifier = Modifier.fillMaxWidth().height(48.dp)) {
            Text("Export another")
        }
    } else {
        if (error != null) {
            Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        Button(
            onClick = { onStart(ExportOptions(resolutionShortEdge = resolution, fps = fps, preferLossless = preferLossless)) },
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) {
            Text(if (preferLossless && report.strategy == ExportStrategy.PURE_LOSSLESS) "Export lossless" else "Export MP4")
        }
    }
}

@Composable
private fun SettingsSheetBody(gpu: GpuProbeReport) {
    SheetHeader("Engine diagnostics")
    HorizontalDivider(color = LocalStudioColors.current.hairline)
    DiagnosticRow("Active backend", gpu.selectedBackend.uppercase())
    DiagnosticRow("Vulkan available", if (gpu.vulkanAvailable) "Yes" else "No")
    DiagnosticRow("Device", gpu.vulkanDeviceName)
    DiagnosticRow("Vulkan API", gpu.vulkanApiVersion)
    DiagnosticRow("Compute queue", if (gpu.hasComputeQueue) "Supported" else "No")
    DiagnosticRow("Max texture", if (gpu.maxImageDim > 0) "${gpu.maxImageDim}px" else "Auto")
    DiagnosticRow("Network permission", "None (100% offline)")
    DiagnosticRow("License", "MIT")
    Spacer(Modifier.height(4.dp))
    Text(gpu.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun DiagnosticRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Text(value, style = TabularMonoStyle.copy(color = MaterialTheme.colorScheme.onSurface))
    }
}
