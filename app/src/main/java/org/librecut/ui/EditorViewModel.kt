package org.librecut.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.librecut.media.AudioAnalysisEngine
import org.librecut.media.ExportEngine
import org.librecut.media.ExportResult
import org.librecut.media.SafMediaStore
import org.librecut.nativecore.AspectRatio
import org.librecut.nativecore.AudioConfig
import org.librecut.nativecore.CanvasBackground
import org.librecut.nativecore.ChromaKeyConfig
import org.librecut.nativecore.Clip
import org.librecut.nativecore.ColorGrading
import org.librecut.nativecore.EasingCurve
import org.librecut.nativecore.ExportOptions
import org.librecut.nativecore.GpuProbeReport
import org.librecut.nativecore.Keyframe
import org.librecut.nativecore.KeyframeProperty
import org.librecut.nativecore.LosslessReport
import org.librecut.nativecore.LutMeta
import org.librecut.nativecore.MaskConfig
import org.librecut.nativecore.NativeCore
import org.librecut.nativecore.Project
import org.librecut.nativecore.ProjectSummary
import org.librecut.nativecore.SpeedConfig
import org.librecut.nativecore.StickerConfig
import org.librecut.nativecore.TextConfig
import org.librecut.nativecore.TrackKind
import org.librecut.nativecore.Transform
import org.librecut.nativecore.Transition
import org.librecut.nativecore.VideoEffect
import java.util.UUID

sealed interface ActiveSheet {
    data object None : ActiveSheet
    data object Speed : ActiveSheet
    data object Adjust : ActiveSheet
    data object Filters : ActiveSheet
    data object Effects : ActiveSheet
    data object Transition : ActiveSheet
    data object Mask : ActiveSheet
    data object Chroma : ActiveSheet
    data object Text : ActiveSheet
    data object Sticker : ActiveSheet
    data object Audio : ActiveSheet
    data object Canvas : ActiveSheet
    data object Export : ActiveSheet
    data object Settings : ActiveSheet
}

data class ExportUiState(
    val running: Boolean = false,
    val progress: Float = 0f,
    val status: String = "",
    val result: ExportResult? = null,
    val error: String? = null,
)

data class EditorUiState(
    val projects: List<ProjectSummary> = emptyList(),
    val activeProject: Project? = null,
    val selectedClipId: String? = null,
    val playheadUs: Long = 0L,
    val isPlaying: Boolean = false,
    val timelineZoomPxPerSec: Float = 72f,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val snapEnabled: Boolean = true,
    val losslessReport: LosslessReport = LosslessReport(),
    val gpuReport: GpuProbeReport = GpuProbeReport(),
    val builtinLuts: List<LutMeta> = listOf(LutMeta("none", "Original")),
    val waveforms: Map<String, List<Float>> = emptyMap(),
    val activeSheet: ActiveSheet = ActiveSheet.None,
    val exportState: ExportUiState = ExportUiState(),
    val message: String? = null,
    val isBusy: Boolean = false,
) {
    val selectedClip: Clip?
        get() = activeProject?.tracks?.flatMap { it.clips }?.firstOrNull { it.id == selectedClipId }
}

class EditorViewModel(application: Application) : AndroidViewModel(application) {
    private val _state = MutableStateFlow(EditorUiState())
    val state: StateFlow<EditorUiState> = _state.asStateFlow()

    private val undoStack = ArrayDeque<Project>()
    private val redoStack = ArrayDeque<Project>()
    private var playbackJob: Job? = null

    init {
        refreshDiagnostics()
        refreshProjects()
    }

    private fun refreshDiagnostics() {
        viewModelScope.launch(Dispatchers.Default) {
            val gpu = NativeCore.safeProbeGpu()
            val luts = NativeCore.safeListLuts()
            _state.update { it.copy(gpuReport = gpu, builtinLuts = luts) }
        }
    }

    fun refreshProjects() {
        val dir = SafMediaStore.projectsDir(getApplication()).absolutePath
        viewModelScope.launch(Dispatchers.IO) {
            val list = if (NativeCore.isLoaded) {
                runCatching {
                    NativeCore.json.decodeFromString<List<ProjectSummary>>(NativeCore.listProjects(dir))
                }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            _state.update { it.copy(projects = list) }
        }
    }

    fun createProject(name: String = "Untitled cut", quickLossless: Boolean = false) {
        val now = System.currentTimeMillis()
        val id = "proj_${UUID.randomUUID().toString().take(8)}"
        val project = Project(
            id = id,
            name = if (quickLossless) "Quick cut" else name,
            createdAtMs = now,
            updatedAtMs = now,
        )
        undoStack.clear()
        redoStack.clear()
        _state.update {
            it.copy(
                activeProject = project,
                selectedClipId = null,
                playheadUs = 0L,
                isPlaying = false,
                canUndo = false,
                canRedo = false,
                activeSheet = ActiveSheet.None,
            )
        }
        persistProject(project)
        updateLosslessReport(project)
    }

    fun openProject(id: String) {
        val dir = SafMediaStore.projectsDir(getApplication()).absolutePath
        viewModelScope.launch(Dispatchers.IO) {
            if (!NativeCore.isLoaded) return@launch
            val loaded = runCatching {
                NativeCore.json.decodeFromString<Project>(NativeCore.loadProject(dir, id))
            }.getOrNull() ?: return@launch
            undoStack.clear()
            redoStack.clear()
            _state.update {
                it.copy(
                    activeProject = loaded,
                    selectedClipId = loaded.tracks.firstOrNull()?.clips?.firstOrNull()?.id,
                    playheadUs = 0L,
                    isPlaying = false,
                    canUndo = false,
                    canRedo = false,
                    activeSheet = ActiveSheet.None,
                )
            }
            updateLosslessReport(loaded)
        }
    }

    fun deleteProject(id: String) {
        val dir = SafMediaStore.projectsDir(getApplication()).absolutePath
        viewModelScope.launch(Dispatchers.IO) {
            if (NativeCore.isLoaded) NativeCore.deleteProject(dir, id)
            refreshProjects()
        }
    }

    fun closeEditor() {
        stopPlayback()
        _state.value.activeProject?.let { persistProject(it) }
        _state.update { it.copy(activeProject = null, activeSheet = ActiveSheet.None, selectedClipId = null) }
        refreshProjects()
    }

    fun importVideoUri(uri: Uri, asOverlay: Boolean = false) {
        viewModelScope.launch {
            _state.update { it.copy(isBusy = true, message = "Importing media") }
            val result = withContext(Dispatchers.IO) {
                runCatching { SafMediaStore.importMedia(getApplication(), uri) }
            }
            result.onFailure { err ->
                _state.update { it.copy(isBusy = false, message = err.message ?: "Import failed") }
                return@launch
            }
            val media = result.getOrThrow()
            val clipId = "clip_${UUID.randomUUID().toString().take(8)}"
            val kind = if (asOverlay) TrackKind.OVERLAY else TrackKind.MAIN_VIDEO

            mutateProject { proj ->
                val targetTrack = proj.tracks.first { it.kind == kind }
                val startUs = if (kind == TrackKind.MAIN_VIDEO) {
                    targetTrack.clips.sumOf { it.durationUs }
                } else {
                    _state.value.playheadUs
                }
                val newClip = Clip(
                    id = clipId,
                    sourceUri = media.uriString,
                    sourcePath = media.localPath,
                    sourceName = media.displayName,
                    timelineStartUs = startUs,
                    sourceInUs = 0L,
                    sourceOutUs = media.durationUs,
                    sourceDurationUs = media.durationUs,
                )
                val updatedTracks = proj.tracks.map { t ->
                    if (t.kind == kind) t.copy(clips = t.clips + newClip) else t
                }
                repackMain(proj.copy(tracks = updatedTracks))
            }
            _state.update { it.copy(isBusy = false, selectedClipId = clipId, message = null) }

            if (media.hasAudio) {
                launch {
                    val (peaks, beats) = AudioAnalysisEngine.analyzeClipAudio(media.localPath)
                    if (peaks.isNotEmpty()) {
                        _state.update { it.copy(waveforms = it.waveforms + (clipId to peaks)) }
                    }
                    if (beats.isNotEmpty()) {
                        mutateClipQuiet(clipId) { c ->
                            c.copy(audio = c.audio.copy(beatMarkersUs = beats))
                        }
                    }
                }
            }
        }
    }

    fun importAudioUri(uri: Uri) {
        viewModelScope.launch {
            _state.update { it.copy(isBusy = true, message = "Importing audio") }
            val result = withContext(Dispatchers.IO) {
                runCatching { SafMediaStore.importMedia(getApplication(), uri) }
            }
            result.onFailure { err ->
                _state.update { it.copy(isBusy = false, message = err.message ?: "Audio import failed") }
                return@launch
            }
            val media = result.getOrThrow()
            val clipId = "aud_${UUID.randomUUID().toString().take(8)}"
            mutateProject { proj ->
                val newClip = Clip(
                    id = clipId,
                    sourceUri = media.uriString,
                    sourcePath = media.localPath,
                    sourceName = media.displayName,
                    timelineStartUs = _state.value.playheadUs,
                    sourceInUs = 0L,
                    sourceOutUs = media.durationUs,
                    sourceDurationUs = media.durationUs,
                )
                proj.copy(tracks = proj.tracks.map { t ->
                    if (t.kind == TrackKind.AUDIO) t.copy(clips = t.clips + newClip) else t
                })
            }
            _state.update { it.copy(isBusy = false, selectedClipId = clipId, message = null) }
            val (peaks, beats) = AudioAnalysisEngine.analyzeClipAudio(media.localPath)
            if (peaks.isNotEmpty()) _state.update { it.copy(waveforms = it.waveforms + (clipId to peaks)) }
            if (beats.isNotEmpty()) mutateClipQuiet(clipId) { c -> c.copy(audio = c.audio.copy(beatMarkersUs = beats)) }
        }
    }

    fun selectClip(clipId: String?) {
        _state.update { it.copy(selectedClipId = clipId) }
    }

    fun seekTo(us: Long) {
        val maxDur = _state.value.activeProject?.totalDurationUs ?: 0L
        _state.update { it.copy(playheadUs = us.coerceIn(0L, maxDur)) }
    }

    fun setZoom(pxPerSec: Float) {
        _state.update { it.copy(timelineZoomPxPerSec = pxPerSec.coerceIn(24f, 240f)) }
    }

    fun toggleSnap() {
        _state.update { it.copy(snapEnabled = !it.snapEnabled) }
    }

    fun togglePlayback() {
        if (_state.value.isPlaying) {
            stopPlayback()
        } else {
            val dur = _state.value.activeProject?.totalDurationUs ?: 0L
            if (dur <= 0L) return
            if (_state.value.playheadUs >= dur) seekTo(0L)
            _state.update { it.copy(isPlaying = true) }
            playbackJob = viewModelScope.launch {
                var lastMs = System.currentTimeMillis()
                while (_state.value.isPlaying) {
                    delay(16)
                    val now = System.currentTimeMillis()
                    val deltaUs = (now - lastMs) * 1000L
                    lastMs = now
                    val total = _state.value.activeProject?.totalDurationUs ?: 0L
                    val next = _state.value.playheadUs + deltaUs
                    if (next >= total) {
                        _state.update { it.copy(playheadUs = total, isPlaying = false) }
                    } else {
                        _state.update { it.copy(playheadUs = next) }
                    }
                }
            }
        }
    }

    private fun stopPlayback() {
        playbackJob?.cancel()
        playbackJob = null
        _state.update { it.copy(isPlaying = false) }
    }

    fun splitAtPlayhead() {
        val proj = _state.value.activeProject ?: return
        val ph = _state.value.playheadUs
        val target = _state.value.selectedClip
            ?.takeIf { ph > it.timelineStartUs + 50_000L && ph < it.timelineEndUs - 50_000L }
            ?: proj.tracks.firstOrNull { it.kind == TrackKind.MAIN_VIDEO }?.clips
                ?.firstOrNull { ph > it.timelineStartUs + 50_000L && ph < it.timelineEndUs - 50_000L }
        if (target == null) {
            _state.update { it.copy(message = "Move playhead inside a clip to split") }
            return
        }
        val rightId = "clip_${UUID.randomUUID().toString().take(8)}"
        mutateProject { p ->
            val localTl = ph - target.timelineStartUs
            val srcDelta = (localTl.toDouble() * target.speed.constantRate.coerceIn(0.1f, 100f)).toLong()
            val splitSrc = (target.sourceInUs + srcDelta).coerceIn(target.sourceInUs + 50_000L, target.sourceOutUs - 50_000L)
            val left = target.copy(
                sourceOutUs = splitSrc,
                keyframes = target.keyframes.filter { it.timeUs <= localTl },
            )
            val right = target.copy(
                id = rightId,
                sourceInUs = splitSrc,
                timelineStartUs = ph,
                transitionIn = Transition(),
                keyframes = target.keyframes.filter { it.timeUs >= localTl }.map { it.copy(timeUs = it.timeUs - localTl) },
            )
            val updated = p.tracks.map { t ->
                val idx = t.clips.indexOfFirst { it.id == target.id }
                if (idx < 0) t else {
                    val copy = t.clips.toMutableList()
                    copy[idx] = left
                    copy.add(idx + 1, right)
                    t.copy(clips = copy)
                }
            }
            repackMain(p.copy(tracks = updated))
        }
        _state.update { it.copy(selectedClipId = rightId) }
    }

    fun deleteSelectedClip() {
        val id = _state.value.selectedClipId ?: return
        mutateProject { p ->
            repackMain(p.copy(tracks = p.tracks.map { t -> t.copy(clips = t.clips.filterNot { it.id == id }) }))
        }
        _state.update { it.copy(selectedClipId = null) }
    }

    fun duplicateSelectedClip() {
        val clip = _state.value.selectedClip ?: return
        val newId = "clip_${UUID.randomUUID().toString().take(8)}"
        mutateProject { p ->
            val updated = p.tracks.map { t ->
                val idx = t.clips.indexOfFirst { it.id == clip.id }
                if (idx < 0) t else {
                    val copy = t.clips.toMutableList()
                    copy.add(idx + 1, clip.copy(id = newId, timelineStartUs = clip.timelineEndUs))
                    t.copy(clips = copy)
                }
            }
            repackMain(p.copy(tracks = updated))
        }
        _state.update { it.copy(selectedClipId = newId) }
    }

    fun toggleReverseSelected() {
        val id = _state.value.selectedClipId ?: return
        mutateClip(id) { it.copy(reversed = !it.reversed) }
    }

    fun insertFreezeFrame() {
        val clip = _state.value.selectedClip ?: return
        val ph = _state.value.playheadUs.coerceIn(clip.timelineStartUs, clip.timelineEndUs)
        val local = ph - clip.timelineStartUs
        val srcPt = (clip.sourceInUs + (local * clip.speed.constantRate).toLong()).coerceIn(clip.sourceInUs, clip.sourceOutUs)
        val frzId = "frz_${UUID.randomUUID().toString().take(8)}"
        mutateProject { p ->
            val frz = clip.copy(
                id = frzId,
                sourceInUs = srcPt,
                sourceOutUs = srcPt + 2_000_000L,
                sourceDurationUs = maxOf(clip.sourceDurationUs, srcPt + 2_000_000L),
                isFreezeFrame = true,
                audio = clip.audio.copy(muted = true),
                transitionIn = Transition(),
            )
            val updated = p.tracks.map { t ->
                val idx = t.clips.indexOfFirst { it.id == clip.id }
                if (idx < 0) t else {
                    val copy = t.clips.toMutableList()
                    copy.add(idx + 1, frz)
                    t.copy(clips = copy)
                }
            }
            repackMain(p.copy(tracks = updated))
        }
        _state.update { it.copy(selectedClipId = frzId) }
    }

    fun addTextClip(cfg: TextConfig) {
        val id = "txt_${UUID.randomUUID().toString().take(8)}"
        mutateProject { p ->
            val clip = Clip(
                id = id,
                sourceName = cfg.text.take(24),
                timelineStartUs = _state.value.playheadUs,
                sourceInUs = 0L,
                sourceOutUs = 3_000_000L,
                sourceDurationUs = 3_000_000L,
                text = cfg,
            )
            p.copy(tracks = p.tracks.map { t -> if (t.kind == TrackKind.TEXT) t.copy(clips = t.clips + clip) else t })
        }
        _state.update { it.copy(selectedClipId = id) }
    }

    fun addStickerClip(stickerId: String, label: String) {
        val id = "stk_${UUID.randomUUID().toString().take(8)}"
        mutateProject { p ->
            val clip = Clip(
                id = id,
                sourceName = label,
                timelineStartUs = _state.value.playheadUs,
                sourceInUs = 0L,
                sourceOutUs = 3_000_000L,
                sourceDurationUs = 3_000_000L,
                sticker = StickerConfig(stickerId, label),
            )
            p.copy(tracks = p.tracks.map { t -> if (t.kind == TrackKind.STICKER) t.copy(clips = t.clips + clip) else t })
        }
        _state.update { it.copy(selectedClipId = id) }
    }

    fun importSrtText(raw: String) {
        val entries = NativeCore.safeParseSrt(raw)
        if (entries.isEmpty()) {
            _state.update { it.copy(message = "No valid SRT captions found") }
            return
        }
        mutateProject { p ->
            val clips = entries.map { e ->
                Clip(
                    id = "srt_${UUID.randomUUID().toString().take(6)}",
                    sourceName = e.text.take(20),
                    timelineStartUs = e.startUs,
                    sourceInUs = 0L,
                    sourceOutUs = (e.endUs - e.startUs).coerceAtLeast(300_000L),
                    sourceDurationUs = (e.endUs - e.startUs).coerceAtLeast(300_000L),
                    text = TextConfig(text = e.text, sizeSp = 22f, backgroundArgb = 0xAA111114L),
                )
            }
            p.copy(tracks = p.tracks.map { t -> if (t.kind == TrackKind.TEXT) t.copy(clips = t.clips + clips) else t })
        }
        _state.update { it.copy(message = "Imported ${entries.size} captions") }
    }

    fun addKeyframeAtPlayhead(property: KeyframeProperty = KeyframeProperty.SCALE) {
        val clip = _state.value.selectedClip ?: return
        val local = (_state.value.playheadUs - clip.timelineStartUs).coerceIn(0L, clip.durationUs)
        val value = when (property) {
            KeyframeProperty.SCALE -> clip.transform.scale
            KeyframeProperty.OPACITY -> clip.transform.opacity
            KeyframeProperty.ROTATION -> clip.transform.rotationDeg
            KeyframeProperty.X -> clip.transform.x
            KeyframeProperty.Y -> clip.transform.y
            KeyframeProperty.VOLUME -> clip.audio.volume
            KeyframeProperty.BRIGHTNESS -> clip.colorGrading.brightness
            KeyframeProperty.CONTRAST -> clip.colorGrading.contrast
            KeyframeProperty.SATURATION -> clip.colorGrading.saturation
        }
        mutateClip(clip.id) { c ->
            val kf = Keyframe(
                id = "kf_${UUID.randomUUID().toString().take(6)}",
                property = property,
                timeUs = local,
                value = value,
                easing = EasingCurve("ease_in_out"),
            )
            c.copy(keyframes = (c.keyframes.filterNot { it.property == property && kotlin.math.abs(it.timeUs - local) < 25_000L } + kf).sortedBy { it.timeUs })
        }
    }

    fun updateSpeed(speed: SpeedConfig) {
        val id = _state.value.selectedClipId ?: return
        mutateClip(id, repack = true) { it.copy(speed = speed) }
    }

    fun updateColorGrading(grading: ColorGrading) {
        val id = _state.value.selectedClipId ?: return
        mutateClip(id) { it.copy(colorGrading = grading) }
    }

    fun updateEffect(effect: VideoEffect) {
        val id = _state.value.selectedClipId ?: return
        mutateClip(id) { it.copy(effect = effect) }
    }

    fun updateTransition(transition: Transition) {
        val id = _state.value.selectedClipId ?: return
        mutateClip(id) { it.copy(transitionIn = transition) }
    }

    fun updateMask(mask: MaskConfig) {
        val id = _state.value.selectedClipId ?: return
        mutateClip(id) { it.copy(mask = mask) }
    }

    fun updateChromaKey(ck: ChromaKeyConfig) {
        val id = _state.value.selectedClipId ?: return
        mutateClip(id) { it.copy(chromaKey = ck) }
    }

    fun updateAudio(audio: AudioConfig) {
        val id = _state.value.selectedClipId ?: return
        mutateClip(id) { it.copy(audio = audio) }
    }

    fun updateTransform(transform: Transform) {
        val id = _state.value.selectedClipId ?: return
        mutateClip(id) { it.copy(transform = transform) }
    }

    fun updateAspectRatio(ratio: AspectRatio) {
        mutateProject { it.copy(aspectRatio = ratio) }
    }

    fun updateBackground(bg: CanvasBackground) {
        mutateProject { it.copy(background = bg) }
    }

    fun updateFps(fps: Int) {
        mutateProject { it.copy(fps = fps.coerceIn(24, 60)) }
    }

    fun toggleTrackMute(trackId: String) {
        mutateProject { p ->
            p.copy(tracks = p.tracks.map { t -> if (t.id == trackId) t.copy(muted = !t.muted) else t })
        }
    }

    fun undo() {
        val curr = _state.value.activeProject ?: return
        val prev = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(curr)
        _state.update {
            it.copy(
                activeProject = prev,
                canUndo = undoStack.isNotEmpty(),
                canRedo = redoStack.isNotEmpty(),
            )
        }
        persistProject(prev)
        updateLosslessReport(prev)
    }

    fun redo() {
        val curr = _state.value.activeProject ?: return
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(curr)
        _state.update {
            it.copy(
                activeProject = next,
                canUndo = undoStack.isNotEmpty(),
                canRedo = redoStack.isNotEmpty(),
            )
        }
        persistProject(next)
        updateLosslessReport(next)
    }

    fun openSheet(sheet: ActiveSheet) {
        _state.update { it.copy(activeSheet = sheet) }
    }

    fun dismissSheet() {
        _state.update { it.copy(activeSheet = ActiveSheet.None) }
    }

    fun clearMessage() {
        _state.update { it.copy(message = null) }
    }

    fun clearExportState() {
        _state.update { it.copy(exportState = ExportUiState()) }
    }

    fun runExport(options: ExportOptions) {
        val proj = _state.value.activeProject ?: return
        if (_state.value.exportState.running) return
        stopPlayback()
        _state.update {
            it.copy(exportState = ExportUiState(running = true, progress = 0.05f, status = "Analyzing cuts"))
        }
        viewModelScope.launch {
            runCatching {
                ExportEngine.exportProject(getApplication(), proj, options) { p, label ->
                    _state.update {
                        it.copy(exportState = it.exportState.copy(running = true, progress = p, status = label))
                    }
                }
            }.onSuccess { result ->
                _state.update {
                    it.copy(exportState = ExportUiState(running = false, progress = 1f, status = "Saved", result = result))
                }
            }.onFailure { err ->
                _state.update {
                    it.copy(exportState = ExportUiState(running = false, progress = 0f, error = err.message ?: "Export failed"))
                }
            }
        }
    }

    private fun mutateClip(clipId: String, repack: Boolean = false, transform: (Clip) -> Clip) {
        mutateProject { p ->
            val updated = p.tracks.map { t ->
                t.copy(clips = t.clips.map { c -> if (c.id == clipId) transform(c) else c })
            }
            val next = p.copy(tracks = updated)
            if (repack) repackMain(next) else next
        }
    }

    private fun mutateClipQuiet(clipId: String, transform: (Clip) -> Clip) {
        val curr = _state.value.activeProject ?: return
        val next = curr.copy(
            tracks = curr.tracks.map { t ->
                t.copy(clips = t.clips.map { c -> if (c.id == clipId) transform(c) else c })
            },
        )
        _state.update { it.copy(activeProject = next) }
        persistProject(next)
    }

    private fun mutateProject(transform: (Project) -> Project) {
        val curr = _state.value.activeProject ?: return
        if (undoStack.size >= 150) undoStack.removeFirst()
        undoStack.addLast(curr)
        redoStack.clear()
        val next = transform(curr).copy(updatedAtMs = System.currentTimeMillis())
        _state.update {
            it.copy(
                activeProject = next,
                canUndo = undoStack.isNotEmpty(),
                canRedo = false,
            )
        }
        persistProject(next)
        updateLosslessReport(next)
    }

    private fun repackMain(p: Project): Project = p.copy(
        tracks = p.tracks.map { t ->
            if (t.kind != TrackKind.MAIN_VIDEO) t else {
                var cursor = 0L
                val repacked = t.clips.map { c ->
                    val out = c.copy(timelineStartUs = cursor)
                    cursor += out.durationUs
                    out
                }
                t.copy(clips = repacked)
            }
        },
    )

    private fun persistProject(p: Project) {
        val dir = SafMediaStore.projectsDir(getApplication()).absolutePath
        viewModelScope.launch(Dispatchers.IO) {
            if (NativeCore.isLoaded) {
                NativeCore.saveProject(dir, NativeCore.json.encodeToString(p))
            }
        }
    }

    private fun updateLosslessReport(p: Project) {
        viewModelScope.launch(Dispatchers.Default) {
            val report = NativeCore.safeAnalyzeLossless(p)
            _state.update { it.copy(losslessReport = report) }
        }
    }
}
